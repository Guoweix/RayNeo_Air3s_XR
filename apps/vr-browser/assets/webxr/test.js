'use strict';

const desktopUA = navigator.userAgent;
const desktopHints = navigator.userAgentData;
console.log((desktopUA.includes('Windows NT 10.0; Win64; x64')
    && (!desktopHints || (!desktopHints.mobile && desktopHints.platform === 'Windows'))
    ? 'PASS desktop navigator.userAgent: ' : 'FAIL desktop navigator.userAgent: ') + desktopUA);

const main = document.querySelector('main');
const status = document.querySelector('#status');
const enter = document.querySelector('#enter');
const exit = document.querySelector('#exit');
const canvas = document.querySelector('#output');
let session;

function report(message) {
    status.textContent = message;
    console.log('XRDesk test: ' + message);
}

function assert(condition, message) {
    if (!condition) throw new Error(message);
}

function renderer(gl) {
    const program = gl.createProgram();
    function attach(type, source) {
        const shader = gl.createShader(type);
        gl.shaderSource(shader, source);
        gl.compileShader(shader);
        assert(gl.getShaderParameter(shader, gl.COMPILE_STATUS), gl.getShaderInfoLog(shader));
        gl.attachShader(program, shader);
        gl.deleteShader(shader);
    }
    attach(gl.VERTEX_SHADER, `#version 300 es
        layout(location = 0) in vec3 position;
        layout(location = 1) in vec3 color;
        uniform mat4 projection, view;
        out vec3 rgb;
        void main() {
            rgb = color;
            gl_Position = projection * view * vec4(position, 1.0);
        }`);
    attach(gl.FRAGMENT_SHADER, `#version 300 es
        precision mediump float;
        in vec3 rgb;
        out vec4 pixel;
        void main() { pixel = vec4(rgb, 1.0); }`);
    gl.linkProgram(program);
    assert(gl.getProgramParameter(program, gl.LINK_STATUS), gl.getProgramInfoLog(program));
    const projection = gl.getUniformLocation(program, 'projection');
    const view = gl.getUniformLocation(program, 'view');
    const vertices = [];
    function rectangle(left, bottom, right, top, z, color) {
        for (const [x, y] of [[left, bottom], [right, bottom], [right, top],
            [left, bottom], [right, top], [left, top]]) vertices.push(x, y, z, ...color);
    }
    // Both eyes draw this same scene. The near green target has the largest disparity.
    rectangle(-3, -2, 3, 2, -3, [0.10, 0.22, 0.42]);
    for (let i = -10; i <= 10; i++) {
        const x = i * 0.3;
        rectangle(x, -1.8, x + 0.018, 1.8, -2.99, [0.22, 0.38, 0.55]);
    }
    rectangle(-0.85, -0.56, -0.30, 0.59, -1.6, [0.94, 0.44, 0.26]);
    rectangle(0.27, -0.62, 0.83, 0.50, -1.6, [0.62, 0.46, 0.94]);
    rectangle(-0.18, -0.15, 0.18, 0.15, -0.55, [0.15, 0.92, 0.52]);

    const buffer = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(vertices), gl.STATIC_DRAW);
    gl.vertexAttribPointer(0, 3, gl.FLOAT, false, 24, 0);
    gl.vertexAttribPointer(1, 3, gl.FLOAT, false, 24, 12);
    gl.enableVertexAttribArray(0);
    gl.enableVertexAttribArray(1);

    return {
        draw(layer, pose) {
            gl.bindFramebuffer(gl.FRAMEBUFFER, layer.framebuffer);
            gl.disable(gl.SCISSOR_TEST);
            gl.enable(gl.DEPTH_TEST);
            gl.clearColor(0.028, 0.06, 0.105, 1);
            gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
            gl.useProgram(program);
            for (const eye of pose.views) {
                const { x, y, width, height } = layer.getViewport(eye);
                gl.viewport(x, y, width, height);
                gl.uniformMatrix4fv(projection, false, eye.projectionMatrix);
                gl.uniformMatrix4fv(view, false, eye.transform.inverse.matrix);
                gl.drawArrays(gl.TRIANGLES, 0, vertices.length / 6);
            }
        },
        dispose() {
            gl.deleteBuffer(buffer);
            gl.deleteProgram(program);
        }
    };
}

function targetCenter(gl, { x, width, height }) {
    const pixels = new Uint8Array(width * 4);
    gl.readPixels(x, height / 2, width, 1, gl.RGBA, gl.UNSIGNED_BYTE, pixels);
    let sum = 0, count = 0;
    for (let i = 0; i < width; i++) {
        if (pixels[i * 4 + 1] > 210 && pixels[i * 4] < 70) {
            sum += i;
            count++;
        }
    }
    assert(count > 0, 'Missing green target in XR framebuffer');
    return Math.round(sum / count);
}

const headCheck = document.querySelector('#head-check');
headCheck.addEventListener('click', () => {
    const enabled = headCheck.getAttribute('aria-pressed') !== 'true';
    headCheck.setAttribute('aria-pressed', String(enabled));
    report(enabled ? 'Head pose checks enabled' : 'Head pose checks disabled');
});

function viewAngles(view) {
    // The view matrix is the transpose of the eye's rotation.
    const m = view.transform.inverse.matrix;
    const degrees = 180 / Math.PI;
    return [Math.atan2(m[2], m[10]), Math.asin(-m[6]), Math.atan2(m[4], m[5])]
        .map(value => value * degrees);
}

function checkHeadAngles(views, expected) {
    for (const view of views) {
        const measured = viewAngles(view);
        assert(measured.every((angle, i) => Math.abs(angle - expected[i]) < 0.01),
            view.eye + ' view yaw/pitch/roll ' + measured.join('/') + ' expected ' + expected.join('/'));
    }
    return viewAngles(views[0]).map(angle => Math.abs(angle) < 0.005 ? '0.00' : angle.toFixed(2)).join('/');
}

async function start() {
    enter.disabled = true;
    try {
        const xrSession = await navigator.xr.requestSession('immersive-vr');
        session = xrSession;
        let scene;
        let failure;
        xrSession.addEventListener('end', () => {
            if (scene) scene.dispose();
            session = null;
            main.hidden = false;
            canvas.hidden = true;
            exit.hidden = true;
            enter.disabled = false;
            report(failure ? 'FAIL ' + failure.message : 'PASS session ended; Web page restored');
        }, { once: true });

        const gl = canvas.getContext('webgl2', { antialias: false, alpha: false });
        assert(gl, 'WebGL2 unavailable');
        const layer = new XRWebGLLayer(xrSession, gl);
        xrSession.updateRenderState({ baseLayer: layer });
        const space = await xrSession.requestReferenceSpace('local');
        scene = renderer(gl);
        main.hidden = true;
        canvas.hidden = false;
        exit.hidden = false;
        let frames = 0;
        let firstPose;
        let headStage = 0;
        let fallbackMatrix;
        let fallbackFrames = 0;
        const checkingHead = headCheck.getAttribute('aria-pressed') === 'true';
        const startedWithFallback = window.xrDeskPose.read() === 'null';
        function draw(time, frame) {
            try {
                const pose = frame.getViewerPose(space);
                assert(frame.session === xrSession && xrSession.mode === 'immersive-vr',
                    'Expected an immersive-vr frame');
                assert(pose.views.length === 2 && pose.views[0].eye === 'left'
                    && pose.views[1].eye === 'right', 'Expected ordered left/right views');
                const [left, right] = pose.views;
                scene.draw(layer, pose);
                if (++frames === 1) {
                    firstPose = left.transform.inverse.matrix.slice();
                    assert(left.transform.inverse.matrix[12] > 0 &&
                        right.transform.inverse.matrix[12] < 0, 'Missing stereo eye offsets');
                    if (startedWithFallback) {
                        const leftCenter = targetCenter(gl, layer.getViewport(left));
                        const rightCenter = targetCenter(gl, layer.getViewport(right));
                        assert(leftCenter - rightCenter > 30, 'Missing rendered stereo disparity');
                        report('PASS immersive-vr frame; SBS ' + layer.framebufferWidth + 'x'
                            + layer.framebufferHeight + '; target centers left='
                            + leftCenter + ' right=' + rightCenter);
                    }
                } else if (frames === 12) {
                    assert(gl.getError() === gl.NO_ERROR, 'WebGL rendering or SBS presentation failed');
                    if (startedWithFallback && window.xrDeskPose.read() === 'null') {
                        assert(left.transform.inverse.matrix.every((value, i) => value === firstPose[i]),
                            'Pose changed without IMU data');
                        report('PASS no IMU: initial pose stayed fixed');
                    }
                }
                if (checkingHead) {
                    const nativePose = JSON.parse(window.xrDeskPose.read());
                    if (nativePose && headStage < 2) {
                        assert(Number.isFinite(nativePose.timestampNs), 'Missing native pose timestamp');
                        // The shell sends the next command only after the previous assertion passes.
                        const expected = headStage === 0 ? [30, 15, 10] : [0, 0, 0];
                        const measured = viewAngles(left);
                        if (measured.every((angle, i) => Math.abs(angle - expected[i]) < 0.01)) {
                            const angles = checkHeadAngles(pose.views, expected);
                            report(headStage++ === 0
                                ? 'PASS injected yaw/pitch/roll 30/15/10 deg -> view matrix ' + angles + ' deg'
                                : 'PASS recenter -> view matrix ' + angles + ' deg');
                        }
                    } else if (!nativePose && headStage === 2) {
                        const matrix = left.transform.inverse.matrix;
                        if (fallbackMatrix === undefined) fallbackMatrix = matrix.slice();
                        assert(matrix.every((value, i) => value === fallbackMatrix[i]),
                            'Pose changed after losing IMU data');
                        if (++fallbackFrames === 12) {
                            assert(gl.getError() === gl.NO_ERROR, 'Fallback rendering failed');
                            report('PASS no IMU: last orientation held after clearing the injected pose');
                            headStage++;
                        }
                    }
                }
                xrSession.requestAnimationFrame(draw);
            } catch (error) {
                failure = error;
                xrSession.end();
            }
        }
        xrSession.requestAnimationFrame(draw);
    } catch (error) {
        if (session) await session.end();
        enter.disabled = false;
        report('FAIL ' + error.message);
    }
}

enter.addEventListener('click', start);
exit.addEventListener('click', () => session?.end());
document.querySelector('#check-scroll').addEventListener('click', () => {
    report((document.querySelector('.left-eye-page')?.scrollTop ?? window.scrollY) > 0 ? 'PASS page scrolled and button clicked' : 'FAIL expected scrolling');
});
if (location.pathname === '/details.html') {
    document.title = 'Browser navigation test';
    document.querySelector('h1').textContent = document.title;
    const fieldLabel = document.createElement('label');
    fieldLabel.textContent = 'Browser test input ';
    const field = document.createElement('input');
    field.setAttribute('aria-label', 'Browser test input');
    field.value = 'ABCD';
    fieldLabel.append(field);
    document.querySelector('#scroll-test').before(fieldLabel);
    report('PASS allowlisted details page loaded');
} else {
    report('PASS browser test home loaded');
}

(async () => {
    try {
        assert(await navigator.xr.isSessionSupported('immersive-vr'), 'Missing immersive-vr support');
        console.log('XRDesk test: PASS XR available to first page script');
        enter.disabled = false;
    } catch (error) {
        report('FAIL ' + error.message);
    }
})();
