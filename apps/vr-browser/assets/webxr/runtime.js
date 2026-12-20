(() => {
    'use strict';

    const requestFrame = window.requestAnimationFrame.bind(window);
    const cancelFrame = window.cancelAnimationFrame.bind(window);
    const activationRequired = () => new DOMException('Use Enter VR to start', 'SecurityError');
    const unsupported = () => new DOMException('Unsupported XR configuration', 'NotSupportedError');
    let activeSession;
    let pendingDisplay;
    const display = window.xrDeskDisplay;
    const externalPage = location.origin !== "https://xrdesk.local";

    // Chromium keeps reporting the glass touchscreen even when the browser
    // presents a desktop UA. Some sites then classify the device as a tablet
    // and hide their WebXR entry point. Present the input profile of a desktop
    // browser to external pages so the WebXR path stays reachable.
    if (externalPage) {
        try {
            Object.defineProperty(Navigator.prototype, 'maxTouchPoints', {
                configurable: true, get: () => 0
            });
            Object.defineProperty(Navigator.prototype, 'msMaxTouchPoints', {
                configurable: true, get: () => 0
            });
        } catch (error) {}
        try {
            if (typeof NavigatorUAData !== 'undefined') {
                Object.defineProperty(NavigatorUAData.prototype, 'mobile', {
                    configurable: true, get: () => false
                });
            }
        } catch (error) {}
        const originalMatchMedia = window.matchMedia.bind(window);
        window.matchMedia = query => {
            const list = originalMatchMedia(query);
            let matches;
            if (/(?:any-)?pointer\s*:\s*coarse|(?:any-)?hover\s*:\s*none/i.test(query)) {
                matches = false;
            } else if (/(?:any-)?pointer\s*:\s*fine|(?:any-)?hover\s*:\s*hover/i.test(query)) {
                matches = true;
            }
            if (matches !== undefined) {
                try {
                    Object.defineProperty(list, 'matches', {
                        configurable: true, get: () => matches
                    });
                } catch (error) {}
            }
            return list;
        };
        for (let proto = window; proto; proto = Object.getPrototypeOf(proto)) {
            try {
                if (Object.prototype.hasOwnProperty.call(proto, 'ontouchstart')) {
                    delete proto.ontouchstart;
                }
            } catch (error) {}
        }
        console.log('XR Desk desktop input touch=' + navigator.maxTouchPoints
                + ' coarse=' + matchMedia('(pointer: coarse)').matches
                + ' fine=' + matchMedia('(pointer: fine)').matches
                + ' mobile=' + (navigator.userAgentData ? navigator.userAgentData.mobile : 'none'));
    }

    if (display) display.onmessage = event => {
        if (!pendingDisplay) return;
        pendingDisplay(event.data);
    };

    function enterStereo() {
        if (!display) return Promise.reject(unsupported());
        return new Promise((resolve, reject) => {
            const finish = result => {
                clearTimeout(timeout);
                pendingDisplay = null;
                if (result === 'ready') resolve();
                else reject(new DOMException(result, 'AbortError'));
            };
            const timeout = setTimeout(() => {
                display.postMessage('exit');
                finish('Timed out switching to stereo');
            }, 22000);
            pendingDisplay = finish;
            display.postMessage('enter');
        });
    }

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

    let lastOrientation = identity;

    function readDisplayProfile() {
        const profile = JSON.parse(window.xrDeskPose?.displayProfile?.() ?? 'null');
        const eyeWidth = profile?.eyeWidth || 1920;
        const eyeHeight = profile?.eyeHeight || 1080;
        const aspect = eyeWidth / eyeHeight;
        const verticalTangent = Math.tan(46 * Math.PI / 360) / Math.hypot(aspect, 1);
        const projectionScale = (degrees, fallbackTangent) =>
            1 / (degrees > 0 && degrees < 180 ? Math.tan(degrees * Math.PI / 360) : fallbackTangent);
        return {
            eyeWidth, eyeHeight,
            eyeOffset: profile?.eyeOffset ?? 0.032,
            projectionX: projectionScale(profile?.horizontalFovDegrees, verticalTangent * aspect),
            projectionY: projectionScale(profile?.verticalFovDegrees, verticalTangent)
        };
    }

    function sampleOrientation() {
        const pose = JSON.parse(window.xrDeskPose?.read() ?? 'null');
        const norm = pose && Math.hypot(pose.w, pose.x, pose.y, pose.z);
        if (Number.isFinite(norm) && norm > 0) {
            lastOrientation = { w: pose.w / norm, x: pose.x / norm, y: pose.y / norm, z: pose.z / norm };
        }
        return lastOrientation;
    }

    function eyeView(eye, { eyeOffset, projectionX, projectionY }, { w, x, y, z },
            { depthNear: near, depthFar: far }) {
        const offset = eye === 'left' ? -eyeOffset : eyeOffset;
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
        const projectionMatrix = new Float32Array([
            projectionX, 0, 0, 0, 0, projectionY, 0, 0, 0, 0, (far + near) / (near - far), -1,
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

    class XRWebGLLayer {
        constructor(session, gl, options = {}) {
            console.log('XR Desk layer context', gl.constructor && gl.constructor.name);
            if (session !== activeSession || !(gl instanceof WebGL2RenderingContext)) throw unsupported();
            this.session = session;
            this.gl = gl;
            const requested = options.framebufferScaleFactor ?? 1;
            const scale = Number.isFinite(requested) ? Math.max(0.25, Math.min(1, requested)) : 1;
            const { eyeWidth, eyeHeight } = session.displayProfile;
            this.framebufferWidth = 2 * Math.round(eyeWidth * scale);
            this.framebufferHeight = Math.round(eyeHeight * scale);
            this.canvas = gl.canvas;
            this.previousStyle = externalPage ? {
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
            const oldActive = gl.getParameter(gl.ACTIVE_TEXTURE);
            gl.activeTexture(gl.TEXTURE0);
            const oldTexture = gl.getParameter(gl.TEXTURE_BINDING_2D);
            const oldViewport = gl.getParameter(gl.VIEWPORT);
            const scissor = gl.isEnabled(gl.SCISSOR_TEST);
            const depth = gl.isEnabled(gl.DEPTH_TEST);
            const blend = gl.isEnabled(gl.BLEND);
            const cull = gl.isEnabled(gl.CULL_FACE);
            gl.disable(gl.CULL_FACE);
            gl.disable(gl.SCISSOR_TEST);
            gl.disable(gl.DEPTH_TEST);
            gl.disable(gl.BLEND);
            gl.bindFramebuffer(gl.READ_FRAMEBUFFER, null);
            gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, null);
            gl.viewport(0, 0, gl.drawingBufferWidth, gl.drawingBufferHeight);
            gl.useProgram(this.presentProgram);
            gl.bindTexture(gl.TEXTURE_2D, this.color);
            gl.drawArrays(gl.TRIANGLES, 0, 3);
            gl.bindFramebuffer(gl.READ_FRAMEBUFFER, oldRead);
            gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, oldDraw);
            gl.useProgram(oldProgram);
            gl.bindTexture(gl.TEXTURE_2D, oldTexture);
            gl.activeTexture(oldActive);
            gl.viewport(oldViewport[0], oldViewport[1], oldViewport[2], oldViewport[3]);
            if (scissor) gl.enable(gl.SCISSOR_TEST);
            if (depth) gl.enable(gl.DEPTH_TEST);
            if (blend) gl.enable(gl.BLEND);
            if (cull) gl.enable(gl.CULL_FACE);
        }

        dispose() {
            const gl = this.gl;
            gl.deleteFramebuffer(this.framebuffer);
            gl.deleteTexture(this.color);
            gl.deleteProgram(this.presentProgram);
            gl.deleteRenderbuffer(this.depth);
            [gl.canvas.width, gl.canvas.height] = this.previousSize;
            // Restore the DOM position only if this layer moved the page's canvas.
            if (this.previousStyle) {
                Object.assign(this.canvas.style, this.previousStyle);
                if (this.previousParent) {
                    this.previousParent.insertBefore(this.canvas, this.previousNext);
                } else {
                    this.canvas.remove();
                }
            }
        }
    }

    class XRSession extends EventTarget {
        constructor() {
            super();
            this.mode = 'immersive-vr';
            this.displayProfile = readDisplayProfile();
            this.renderState = { baseLayer: null, depthNear: 0.05, depthFar: 100 };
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

        updateRenderState(state = {}) {
            if (this !== activeSession || (state.baseLayer && state.baseLayer.session !== this)) {
                throw new DOMException('Invalid XR layer or session', 'InvalidStateError');
            }
            const next = { ...this.renderState, ...state };
            if (!Number.isFinite(next.depthNear) || !Number.isFinite(next.depthFar)
                    || next.depthNear <= 0 || next.depthFar <= next.depthNear) {
                throw new RangeError('Invalid XR clipping planes');
            }
            this.renderState = next;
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
            const pose = sampleOrientation();
            const projection = this.videoProjection || this.displayProfile;
            const frame = {
                session: this,
                getViewerPose: space => {
                    if (this !== activeSession || !this.spaces.has(space)) return null;
                    const relativePose = this.spaces.get(space) === 'local' ? pose : identity;
                    return { views: [eyeView('left', projection, relativePose, this.renderState),
                        eyeView('right', projection, relativePose, this.renderState)] };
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
            if (!externalPage) window.xrDeskStereoControls?.(false);
            display?.postMessage('exit');
            const event = new Event('end');
            Object.defineProperty(event, 'session', {value: this, enumerable: true});
            this.dispatchEvent(event);
        }
    }

    const xrSystem = Object.assign(new EventTarget(), {
        async isSessionSupported(mode) {
            return mode === 'immersive-vr' && Boolean(display);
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
            if (activeSession || pendingDisplay) {
                throw new DOMException('Session already running', 'InvalidStateError');
            }
            await enterStereo();
            if (!externalPage) window.xrDeskStereoControls?.(true);
            activeSession = new XRSession();
            return activeSession;
        }
    });
    Object.defineProperty(navigator, 'xr', {value: xrSystem});
    window.XRWebGLLayer = XRWebGLLayer;
    // Derive both axes from the original profile on every change, without accumulating zoom.
    window.xrDeskVideoFov = degrees => {
        if (!activeSession) return null;
        const profile = activeSession.displayProfile;
        if (degrees === null) {
            activeSession.videoProjection = null;
        } else if (Number.isFinite(degrees) && degrees >= 30 && degrees <= 150) {
            const projectionX = 1 / Math.tan(degrees * Math.PI / 360);
            const scale = projectionX / profile.projectionX;
            activeSession.videoProjection = {
                eyeOffset: profile.eyeOffset, projectionX, projectionY: profile.projectionY * scale
            };
        }
        const current = activeSession.videoProjection || profile;
        return Math.round(Math.atan(1 / current.projectionX) * 360 / Math.PI);
    };
    window.xrDeskEndSession = () => {
        if (activeSession) {
            activeSession.end();
            return true;
        }
        if (!pendingDisplay) return false;
        display.postMessage('exit');
        pendingDisplay('Stereo request cancelled');
        return true;
    };
})();
