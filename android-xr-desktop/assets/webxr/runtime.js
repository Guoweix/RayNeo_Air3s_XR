(() => {
    'use strict';

    const requestFrame = window.requestAnimationFrame.bind(window);
    const cancelFrame = window.cancelAnimationFrame.bind(window);
    const activationRequired = () => new DOMException('Use Enter VR to start', 'SecurityError');
    const unsupported = () => new DOMException('Unsupported XR configuration', 'NotSupportedError');
    let activeSession;

    // Replace this source with a timestamped IMU pose when hardware is available.
    const poseSource = {
        sample(time) {
            return { yaw: 0.08 * Math.sin(time / 1100), pitch: 0.04 * Math.sin(time / 1700) };
        }
    };

    function eyeView(eye, offset, { yaw, pitch }) {
        const cy = Math.cos(yaw), sy = Math.sin(yaw);
        const cp = Math.cos(pitch), sp = Math.sin(pitch);
        const matrix = new Float32Array([
            cy, 0, -sy, 0, sy * sp, cp, cy * sp, 0, sy * cp, -sp, cy * cp, 0,
            cy * offset, 0, -sy * offset, 1
        ]);
        const inverse = new Float32Array([
            cy, sy * sp, sy * cp, 0, 0, cp, -sp, 0, -sy, cy * sp, cy * cp, 0,
            -offset, 0, 0, 1
        ]);
        const near = 0.05, far = 100;
        const projectionMatrix = new Float32Array([
            1080 / 960, 0, 0, 0, 0, 1, 0, 0, 0, 0, (far + near) / (near - far), -1,
            0, 0, 2 * far * near / (near - far), 0
        ]);
        return { eye, projectionMatrix, transform: { matrix, inverse: { matrix: inverse } } };
    }

    class XRWebGLLayer {
        constructor(session, gl) {
            if (session !== activeSession || !(gl instanceof WebGL2RenderingContext)) throw unsupported();
            this.session = session;
            this.gl = gl;
            this.framebufferWidth = 1920;
            this.framebufferHeight = 1080;
            this.previousSize = [gl.canvas.width, gl.canvas.height];
            gl.canvas.width = this.framebufferWidth;
            gl.canvas.height = this.framebufferHeight;
            const oldRead = gl.getParameter(gl.READ_FRAMEBUFFER_BINDING);
            const oldDraw = gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING);
            const oldBuffer = gl.getParameter(gl.RENDERBUFFER_BINDING);
            this.framebuffer = gl.createFramebuffer();
            gl.bindFramebuffer(gl.FRAMEBUFFER, this.framebuffer);
            this.color = this.attach(gl.COLOR_ATTACHMENT0, gl.RGBA8);
            this.depth = this.attach(gl.DEPTH_ATTACHMENT, gl.DEPTH_COMPONENT16);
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

        getViewport(view) {
            const width = this.framebufferWidth / 2;
            return { x: view.eye === 'left' ? 0 : width, y: 0, width, height: this.framebufferHeight };
        }

        present() {
            const gl = this.gl;
            // WebView on the secondary display composites the default framebuffer to its window.
            const oldRead = gl.getParameter(gl.READ_FRAMEBUFFER_BINDING);
            const oldDraw = gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING);
            const scissor = gl.isEnabled(gl.SCISSOR_TEST);
            gl.disable(gl.SCISSOR_TEST);
            gl.bindFramebuffer(gl.READ_FRAMEBUFFER, this.framebuffer);
            gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, null);
            gl.blitFramebuffer(0, 0, this.framebufferWidth, this.framebufferHeight,
                0, 0, gl.drawingBufferWidth, gl.drawingBufferHeight, gl.COLOR_BUFFER_BIT, gl.NEAREST);
            gl.bindFramebuffer(gl.READ_FRAMEBUFFER, oldRead);
            gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, oldDraw);
            if (scissor) gl.enable(gl.SCISSOR_TEST);
        }

        dispose() {
            const gl = this.gl;
            gl.deleteFramebuffer(this.framebuffer);
            gl.deleteRenderbuffer(this.color);
            gl.deleteRenderbuffer(this.depth);
            [gl.canvas.width, gl.canvas.height] = this.previousSize;
        }
    }

    class XRSession extends EventTarget {
        constructor() {
            super();
            this.mode = 'immersive-vr';
            this.renderState = { baseLayer: null };
            this.layers = new Set();
            this.spaces = new Map();
            this.callbacks = new Map();
            this.nextHandle = 0;
            this.frameHandle = null;
        }

        async requestReferenceSpace(type) {
            if (this !== activeSession) throw new DOMException('Session ended', 'InvalidStateError');
            if (type !== 'local' && type !== 'viewer') throw unsupported();
            const space = new EventTarget();
            this.spaces.set(space, type);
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
            const pose = poseSource.sample(time);
            const frame = {
                session: this,
                getViewerPose: space => {
                    if (this !== activeSession || !this.spaces.has(space)) return null;
                    const relativePose = this.spaces.get(space) === 'local' ? pose : { yaw: 0, pitch: 0 };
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
            this.dispatchEvent(new Event('end'));
        }
    }

    Object.defineProperty(navigator, 'xr', { value: {
        async isSessionSupported(mode) {
            return mode === 'immersive-vr';
        },
        async requestSession(mode, options = {}) {
            if (mode !== 'immersive-vr' || options.requiredFeatures?.some(
                feature => feature !== 'local' && feature !== 'viewer')) throw unsupported();
            if (!navigator.userActivation.isActive) throw activationRequired();
            if (activeSession) throw new DOMException('Session already running', 'InvalidStateError');
            activeSession = new XRSession();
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
