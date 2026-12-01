(() => {
    'use strict';

    const requestFrame = window.requestAnimationFrame.bind(window);
    const cancelFrame = window.cancelAnimationFrame.bind(window);
    const activationRequired = () => new DOMException('Use Enter VR to start', 'SecurityError');
    const unsupported = () => new DOMException('Unsupported XR configuration', 'NotSupportedError');
    let activeSession;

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
        return { eye, projectionMatrix, transform: { matrix, inverse: { matrix: inverse } } };
    }

    class XRWebGLLayer {
        constructor(session, gl, options = {}) {
            if (session !== activeSession || !(gl instanceof WebGL2RenderingContext)) throw unsupported();
            this.session = session;
            this.gl = gl;
            const requested = options.framebufferScaleFactor ?? 1;
            const scale = Number.isFinite(requested) ? Math.max(0.25, Math.min(1, requested)) : 1;
            this.framebufferWidth = 2 * Math.round(960 * scale);
            this.framebufferHeight = Math.round(1080 * scale);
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
