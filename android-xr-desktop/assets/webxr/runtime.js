(() => {
    'use strict';

    const requestFrame = window.requestAnimationFrame.bind(window);
    const cancelFrame = window.cancelAnimationFrame.bind(window);
    const activationRequired = () => new DOMException('Use Enter VR to start', 'SecurityError');
    const unsupported = () => new DOMException('Unsupported XR configuration', 'NotSupportedError');
    let activeSession;
    let videoControls = null;

    // WebXR makes a context XR-compatible before creating a layer. This runtime
    // renders through a normal canvas, so the promise can resolve immediately.
    const makeCompatible = function() { return Promise.resolve(); };
    if (typeof WebGL2RenderingContext !== 'undefined'
            && !WebGL2RenderingContext.prototype.makeXRCompatible) {
        WebGL2RenderingContext.prototype.makeXRCompatible = makeCompatible;
    }
    if (typeof WebGLRenderingContext !== 'undefined'
            && !WebGLRenderingContext.prototype.makeXRCompatible) {
        WebGLRenderingContext.prototype.makeXRCompatible = makeCompatible;
    }

    const identity = { w: 1, x: 0, y: 0, z: 0 };

    function sampleOrientation(time) {
        const pose = JSON.parse(window.xrDeskPose?.read() ?? 'null');
        const norm = pose && Math.hypot(pose.w, pose.x, pose.y, pose.z);
        if (Number.isFinite(norm) && norm > 0) {
            return { w: pose.w / norm, x: pose.x / norm, y: pose.y / norm, z: pose.z / norm };
        }
        // Preserve the original animated orientation when neither native source has a sample.
        const yaw = 0.04 * Math.sin(time / 1100);
        const pitch = 0.02 * Math.sin(time / 1700);
        return { w: Math.cos(yaw) * Math.cos(pitch), x: Math.cos(yaw) * Math.sin(pitch),
            y: Math.sin(yaw) * Math.cos(pitch), z: -Math.sin(yaw) * Math.sin(pitch) };
    }

    function eyeView(eye, offset, { w, x, y, z }) {
        const xx = 1 - 2 * (y * y + z * z), xy = 2 * (x * y - w * z), xz = 2 * (x * z + w * y);
        const yx = 2 * (x * y + w * z), yy = 1 - 2 * (x * x + z * z), yz = 2 * (y * z - w * x);
        const zx = 2 * (x * z - w * y), zy = 2 * (y * z + w * x), zz = 1 - 2 * (x * x + y * y);
        const matrix = new Float32Array([
            xx, yx, zx, 0, xy, yy, zy, 0, xz, yz, zz, 0,
            xx * offset, yx * offset, zx * offset, 1
        ]);
        const inverse = new Float32Array([
            xx, xy, xz, 0, yx, yy, yz, 0, zx, zy, zz, 0, -offset, 0, 0, 1
        ]);
        const near = 0.05, far = 100;
        const projectionMatrix = new Float32Array([
            1080 / 960, 0, 0, 0, 0, 1, 0, 0, 0, 0, (far + near) / (near - far), -1,
            0, 0, 2 * far * near / (near - far), 0
        ]);
        const position = { x: xx * offset, y: yx * offset, z: zx * offset, w: 1 };
        return { eye, projectionMatrix, transform: {
            matrix,
            inverse: {
                matrix: inverse,
                position: { x: -offset, y: 0, z: 0, w: 1 },
                orientation: { x: -x, y: -y, z: -z, w }
            },
            position,
            orientation: { x, y, z, w }
        } };
    }

    function formatTime(seconds) {
        if (!Number.isFinite(seconds)) return '--:--';
        const value = Math.max(0, Math.floor(seconds));
        return Math.floor(value / 60) + ':' + String(value % 60).padStart(2, '0');
    }

    function makeControlButton(label, description) {
        const button = document.createElement('button');
        button.type = 'button';
        button.textContent = label;
        button.setAttribute('aria-label', description);
        return button;
    }

    function updateVideoControls() {
        const controls = videoControls;
        if (!controls || !controls.video) return;
        const video = controls.video;
        const time = formatTime(video.currentTime) + ' / ' + formatTime(video.duration);
        const toggle = video.paused ? '播放' : '暂停';
        const mute = video.muted ? '打开声音' : '静音';
        const seekable = Number.isFinite(video.duration) && video.seekable.length > 0
            && !video.seeking;
        for (const bar of controls.bars) {
            if (bar.time.textContent !== time) bar.time.textContent = time;
            if (bar.toggle.textContent !== toggle) bar.toggle.textContent = toggle;
            if (bar.mute.textContent !== mute) bar.mute.textContent = mute;
            bar.rewind.disabled = !seekable;
            bar.forward.disabled = !seekable;
            bar.toggle.disabled = !video;
            bar.mute.disabled = !video;
        }
    }

    function seekVideo(video, offset) {
        if (!video || video.seeking || !Number.isFinite(video.duration)
                || video.seekable.length === 0) return;
        const from = video.currentTime;
        video.currentTime = Math.min(video.duration, Math.max(0, from + offset));
        updateVideoControls();
    }

    function createVideoControlBar(video, controls, interactive, left) {
        const bar = document.createElement('div');
        bar.className = 'xrdesk-video-controls';
        bar.style.left = left;
        bar.style.pointerEvents = interactive ? 'auto' : 'none';
        bar.style.maxWidth = left === '50%' ? 'calc(100% - 24px)' : 'calc(50% - 24px)';
        if (!interactive) {
            bar.inert = true;
            bar.setAttribute('aria-hidden', 'true');
        }

        const time = document.createElement('output');
        time.className = 'xrdesk-video-time';
        const actions = document.createElement('div');
        actions.className = 'xrdesk-video-actions';
        const rewind = makeControlButton('−15 秒', '后退 15 秒');
        const toggle = makeControlButton('暂停', '播放或暂停');
        const forward = makeControlButton('+15 秒', '前进 15 秒');
        const mute = makeControlButton('静音', '打开或关闭声音');
        const exit = makeControlButton('退出 VR', '退出 VR');
        actions.append(rewind, toggle, forward, mute, exit);
        bar.append(time, actions);
        (document.body || document.documentElement).appendChild(bar);

        const refs = { bar, time, toggle, rewind, forward, mute };
        if (interactive) {
            const bind = (element, action) => element.addEventListener('click', event => {
                event.preventDefault();
                event.stopPropagation();
                action();
            });
            bind(rewind, () => seekVideo(video, -15));
            bind(forward, () => seekVideo(video, 15));
            bind(toggle, () => {
                if (video.paused) video.play().catch(() => {});
                else video.pause();
                updateVideoControls();
            });
            bind(mute, () => {
                video.muted = !video.muted;
                updateVideoControls();
            });
            bind(exit, () => controls.session.end());
        }
        return refs;
    }

    function disposeVideoControls() {
        const controls = videoControls;
        videoControls = null;
        if (!controls) return;
        if (controls.observer) controls.observer.disconnect();
        for (const [target, event, listener] of controls.listeners) {
            target.removeEventListener(event, listener);
        }
        for (const refs of controls.bars) refs.bar.remove();
        if (controls.style) controls.style.remove();
    }

    function installVideoControls(session) {
        if (!window.xrDeskDisplay || videoControls) return;
        const style = document.createElement('style');
        style.textContent = `
            .xrdesk-video-controls {
                position: fixed; bottom: 18px; transform: translateX(-50%);
                z-index: 2147483647; box-sizing: border-box; width: max-content;
                padding: 8px 12px; text-align: center; color: #f2f7fc;
                background: rgba(16, 27, 39, .92); border: 1px solid #455d72;
                border-radius: 18px; font: 16px/1.2 sans-serif;
            }
            .xrdesk-video-time { display: block; margin-bottom: 7px; color: #c7d8e8; }
            .xrdesk-video-actions { display: flex; flex-wrap: wrap; justify-content: center; gap: 6px; }
            .xrdesk-video-actions button {
                min-height: 48px; padding: 5px 14px; border: 1px solid transparent;
                border-radius: 10px; background: #31475b; color: #f2f7fc; font-size: 16px;
            }
            .xrdesk-video-actions button:active { border-color: #8ee4d6; }
            .xrdesk-video-actions button:disabled { opacity: .55; }
            .xrdesk-video-actions button:nth-child(2) {
                background: #8ee4d6; color: #102b29; font-weight: 700;
            }
        `;
        (document.head || document.documentElement).appendChild(style);
        const controls = {
            session, video: null, bars: [], listeners: [], observer: null, style
        };
        videoControls = controls;

        const attach = video => {
            controls.video = video;
            const stereo = window.xrDeskDisplay.stereo ? !!window.xrDeskDisplay.stereo() : true;
            controls.bars.push(createVideoControlBar(
                video, controls, true, stereo ? '25%' : '50%'));
            if (stereo) {
                controls.bars.push(createVideoControlBar(video, controls, false, '75%'));
            }
            const update = () => updateVideoControls();
            for (const event of ['timeupdate', 'durationchange', 'loadedmetadata', 'play',
                'pause', 'volumechange', 'seeking', 'seeked', 'ended']) {
                video.addEventListener(event, update);
                controls.listeners.push([video, event, update]);
            }
            update();
        };

        const video = document.querySelector('video');
        if (video) {
            attach(video);
        } else {
            const observer = new MutationObserver(() => {
                const found = document.querySelector('video');
                if (!found) return;
                observer.disconnect();
                controls.observer = null;
                attach(found);
            });
            controls.observer = observer;
            observer.observe(document.documentElement, { childList: true, subtree: true });
        }
    }

    class XRWebGLLayer {
        constructor(session, gl, options = {}) {
            console.log('XR Desk layer context', gl.constructor && gl.constructor.name);
            if (session !== activeSession || !(gl instanceof WebGL2RenderingContext)) throw unsupported();
            this.session = session;
            this.gl = gl;
            const requested = options.framebufferScaleFactor ?? 1;
            const scale = Number.isFinite(requested) ? Math.max(0.25, Math.min(1, requested)) : 1;
            this.framebufferWidth = 2 * Math.round(960 * scale);
            this.framebufferHeight = Math.round(1080 * scale);
            this.canvas = gl.canvas;
            this.previousStyle = window.xrDeskDisplay ? {
                position: this.canvas.style.position, left: this.canvas.style.left,
                top: this.canvas.style.top, width: this.canvas.style.width,
                height: this.canvas.style.height, zIndex: this.canvas.style.zIndex,
                display: this.canvas.style.display, pointerEvents: this.canvas.style.pointerEvents,
                backgroundColor: this.canvas.style.backgroundColor
            } : null;
            this.previousParent = null;
            this.previousNext = null;
            if (this.previousStyle) {
                // Some WebXR pages keep their drawing canvas off-screen and rely on the
                // headset compositor. Move it into the document so the SBS copy is visible.
                this.previousParent = this.canvas.parentNode;
                this.previousNext = this.canvas.nextSibling;
                (document.body || document.documentElement).appendChild(this.canvas);
            }
            this.previousSize = [gl.canvas.width, gl.canvas.height];
            gl.canvas.width = this.framebufferWidth;
            gl.canvas.height = this.framebufferHeight;
            if (this.previousStyle) {
                Object.assign(this.canvas.style, {
                    position: 'fixed', left: '0', top: '0', width: '100vw',
                    height: '100vh', zIndex: '2147483646', display: 'block',
                    pointerEvents: 'none', backgroundColor: '#000'
                });
            }
            const oldRead = gl.getParameter(gl.READ_FRAMEBUFFER_BINDING);
            const oldDraw = gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING);
            const oldBuffer = gl.getParameter(gl.RENDERBUFFER_BINDING);
            this.framebuffer = gl.createFramebuffer();
            gl.bindFramebuffer(gl.FRAMEBUFFER, this.framebuffer);
            this.color = this.attachColor();
            this.depth = this.attach(gl.DEPTH_ATTACHMENT, gl.DEPTH_COMPONENT16);
            this.presentProgram = this.createPresentProgram();
            const complete = gl.checkFramebufferStatus(gl.FRAMEBUFFER) === gl.FRAMEBUFFER_COMPLETE;
            gl.bindFramebuffer(gl.READ_FRAMEBUFFER, oldRead);
            gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, oldDraw);
            gl.bindRenderbuffer(gl.RENDERBUFFER, oldBuffer);
            if (!complete) {
                this.dispose();
                throw new Error('XR framebuffer is incomplete');
            }
            session.layers.add(this);
            installVideoControls(session);
        }

        attach(attachment, format) {
            const gl = this.gl;
            const buffer = gl.createRenderbuffer();
            gl.bindRenderbuffer(gl.RENDERBUFFER, buffer);
            gl.renderbufferStorage(gl.RENDERBUFFER, format, this.framebufferWidth, this.framebufferHeight);
            gl.framebufferRenderbuffer(gl.FRAMEBUFFER, attachment, gl.RENDERBUFFER, buffer);
            return buffer;
        }

        attachColor() {
            const gl = this.gl;
            const texture = gl.createTexture();
            gl.bindTexture(gl.TEXTURE_2D, texture);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
            gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, this.framebufferWidth,
                this.framebufferHeight, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
            gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0,
                gl.TEXTURE_2D, texture, 0);
            return texture;
        }

        createPresentProgram() {
            const gl = this.gl;
            const program = gl.createProgram();
            const shaders = [
                [gl.VERTEX_SHADER, `#version 300 es
                    out vec2 uv;
                    void main() {
                        uv = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
                        gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
                    }`],
                [gl.FRAGMENT_SHADER, `#version 300 es
                    precision mediump float;
                    in vec2 uv;
                    uniform sampler2D image;
                    out vec4 pixel;
                    void main() { pixel = texture(image, uv); }`]
            ];
            for (const [type, source] of shaders) {
                const shader = gl.createShader(type);
                gl.shaderSource(shader, source);
                gl.compileShader(shader);
                if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
                    throw new Error(gl.getShaderInfoLog(shader));
                }
                gl.attachShader(program, shader);
                gl.deleteShader(shader);
            }
            gl.linkProgram(program);
            if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
                throw new Error(gl.getProgramInfoLog(program));
            }
            return program;
        }

        getViewport(view) {
            const width = this.framebufferWidth / 2;
            return { x: view.eye === 'left' ? 0 : width, y: 0, width, height: this.framebufferHeight };
        }

        present() {
            const gl = this.gl;
            // Draw the resolved XR image into the WebView's default framebuffer. A blit
            // fails when the page's WebGL context is multisampled.
            const oldRead = gl.getParameter(gl.READ_FRAMEBUFFER_BINDING);
            const oldDraw = gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING);
            const oldProgram = gl.getParameter(gl.CURRENT_PROGRAM);
            const oldTexture = gl.getParameter(gl.TEXTURE_BINDING_2D);
            const oldActive = gl.getParameter(gl.ACTIVE_TEXTURE);
            const oldViewport = gl.getParameter(gl.VIEWPORT);
            const scissor = gl.isEnabled(gl.SCISSOR_TEST);
            const depth = gl.isEnabled(gl.DEPTH_TEST);
            const blend = gl.isEnabled(gl.BLEND);
            gl.disable(gl.SCISSOR_TEST);
            gl.disable(gl.DEPTH_TEST);
            gl.disable(gl.BLEND);
            gl.bindFramebuffer(gl.READ_FRAMEBUFFER, null);
            gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, null);
            gl.viewport(0, 0, gl.drawingBufferWidth, gl.drawingBufferHeight);
            gl.useProgram(this.presentProgram);
            gl.activeTexture(gl.TEXTURE0);
            gl.bindTexture(gl.TEXTURE_2D, this.color);
            gl.drawArrays(gl.TRIANGLES, 0, 3);
            gl.bindFramebuffer(gl.READ_FRAMEBUFFER, oldRead);
            gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, oldDraw);
            gl.useProgram(oldProgram);
            gl.activeTexture(oldActive);
            gl.bindTexture(gl.TEXTURE_2D, oldTexture);
            gl.viewport(oldViewport[0], oldViewport[1], oldViewport[2], oldViewport[3]);
            if (scissor) gl.enable(gl.SCISSOR_TEST);
            if (depth) gl.enable(gl.DEPTH_TEST);
            if (blend) gl.enable(gl.BLEND);
        }

        dispose() {
            const gl = this.gl;
            gl.deleteFramebuffer(this.framebuffer);
            gl.deleteTexture(this.color);
            gl.deleteProgram(this.presentProgram);
            gl.deleteRenderbuffer(this.depth);
            [gl.canvas.width, gl.canvas.height] = this.previousSize;
            if (this.previousStyle) Object.assign(this.canvas.style, this.previousStyle);
            if (this.previousParent) {
                this.previousParent.insertBefore(this.canvas, this.previousNext);
            } else if (this.canvas.parentNode) {
                this.canvas.parentNode.removeChild(this.canvas);
            }
        }
    }

    class XRSession extends EventTarget {
        constructor() {
            super();
            this.mode = 'immersive-vr';
            this.renderState = { baseLayer: null };
            this.inputSources = [];
            this.layers = new Set();
            this.spaces = new Map();
            this.callbacks = new Map();
            this.nextHandle = 0;
            this.frameHandle = null;
        }

        async requestReferenceSpace(type) {
            if (this !== activeSession) throw new DOMException('Session ended', 'InvalidStateError');
            if (!['local', 'viewer', 'local-floor', 'bounded-floor'].includes(type)) {
                throw unsupported();
            }
            const space = new EventTarget();
            this.spaces.set(space, type === 'viewer' ? 'viewer' : 'local');
            return space;
        }

        updateRenderState({ baseLayer }) {
            if (this !== activeSession || (baseLayer && baseLayer.session !== this)) {
                throw new DOMException('Invalid XR layer or session', 'InvalidStateError');
            }
            this.renderState = { baseLayer };
        }

        requestAnimationFrame(callback) {
            if (this !== activeSession) return 0;
            const handle = ++this.nextHandle;
            this.callbacks.set(handle, callback);
            if (this.frameHandle === null) this.frameHandle = requestFrame(time => this.render(time));
            return handle;
        }

        cancelAnimationFrame(handle) {
            this.callbacks.delete(handle);
        }

        render(time) {
            this.frameHandle = null;
            const layer = this.renderState.baseLayer;
            const handles = [...this.callbacks.keys()];
            const pose = sampleOrientation(time);
            const frame = {
                session: this,
                getViewerPose: space => {
                    if (this !== activeSession || !this.spaces.has(space)) return null;
                    const relativePose = this.spaces.get(space) === 'local' ? pose : identity;
                    return { views: [eyeView('left', -0.032, relativePose),
                        eyeView('right', 0.032, relativePose)] };
                }
            };
            for (const handle of handles) {
                const callback = this.callbacks.get(handle);
                this.callbacks.delete(handle);
                try {
                    if (callback) callback(time, frame);
                } catch (error) {
                    console.error(error);
                }
            }
            if (layer && this === activeSession && handles.length) layer.present();
        }

        async end() {
            if (this !== activeSession) throw new DOMException('Session ended', 'InvalidStateError');
            activeSession = null;
            if (this.frameHandle !== null) cancelFrame(this.frameHandle);
            this.callbacks.clear();
            this.spaces.clear();
            for (const layer of [...this.layers].reverse()) layer.dispose();
            this.layers.clear();
            disposeVideoControls();
            window.xrDeskDisplay?.setImmersive(false);
            this.dispatchEvent(new Event('end'));
        }
    }

    Object.defineProperty(navigator, 'xr', { value: {
        async isSessionSupported(mode) {
            return mode === 'immersive-vr';
        },
        async requestSession(mode, options = {}) {
            console.log('XR Desk requestSession', mode, JSON.stringify(options),
                'activation=' + navigator.userActivation.isActive);
            const supported = new Set(['local', 'viewer', 'local-floor', 'bounded-floor']);
            if (mode !== 'immersive-vr' || options.requiredFeatures?.some(
                feature => !supported.has(feature))) {
                console.log('XR Desk unsupported required features', options.requiredFeatures);
                throw unsupported();
            }
            if (!navigator.userActivation.isActive) throw activationRequired();
            if (activeSession) throw new DOMException('Session already running', 'InvalidStateError');
            activeSession = new XRSession();
            window.xrDeskDisplay?.setImmersive(true);
            return activeSession;
        }
    } });
    window.XRWebGLLayer = XRWebGLLayer;
    window.xrDeskEndSession = () => {
        if (!activeSession) return false;
        activeSession.end();
        return true;
    };
})();
