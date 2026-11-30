'use strict';

const sampleUrl = 'https://cdn.aframe.io/360-video-boilerplate/video/city.mp4';
const play = document.querySelector('#play');
const exit = document.querySelector('#exit');
const canvas = document.querySelector('#output');
const main = document.querySelector('main');
let activeSession;

function report(message) {
    document.querySelector('#status').textContent = message;
    console.log('360 benchmark: ' + message);
}

function createProgram(gl) {
    const program = gl.createProgram();
    const shaders = [
        [gl.VERTEX_SHADER, `#version 300 es
            out vec2 screen;
            void main() {
                screen = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)) * 2.0 - 1.0;
                gl_Position = vec4(screen, 0.0, 1.0);
            }`],
        [gl.FRAGMENT_SHADER, `#version 300 es
            precision highp float;
            in vec2 screen;
            uniform sampler2D panorama;
            uniform mat3 cameraRotation;
            uniform vec2 projectionScale;
            out vec4 pixel;
            void main() {
                vec3 direction = normalize(cameraRotation * vec3(screen / projectionScale, -1.0));
                vec2 uv = vec2(atan(direction.x, -direction.z) / 6.2831853 + 0.5,
                    0.5 - asin(clamp(direction.y, -1.0, 1.0)) / 3.1415927);
                pixel = texture(panorama, uv);
            }`]
    ];
    for (const [type, source] of shaders) {
        const shader = gl.createShader(type);
        gl.shaderSource(shader, source);
        gl.compileShader(shader);
        if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) throw Error(gl.getShaderInfoLog(shader));
        gl.attachShader(program, shader);
        gl.deleteShader(shader);
    }
    gl.linkProgram(program);
    if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw Error(gl.getProgramInfoLog(program));
    return program;
}

async function start() {
    play.disabled = true;
    let session;
    let cleanUp;
    let error;
    const download = new AbortController();
    let videoUrl;
    const video = document.createElement('video');
    video.playsInline = true;
    video.loop = true;
    video.muted = true;
    try {
        session = await navigator.xr.requestSession('immersive-vr');
        activeSession = session;
        session.addEventListener('end', () => {
            download.abort();
            video.pause();
            video.removeAttribute('src');
            video.load();
            if (videoUrl) URL.revokeObjectURL(videoUrl);
            cleanUp?.();
            activeSession = null;
            canvas.hidden = true;
            exit.hidden = true;
            main.hidden = false;
            play.disabled = false;
            report(error ? error.message : 'Playback ended');
        }, { once: true });
        report('Downloading City 360 for the benchmark…');
        const gl = canvas.getContext('webgl2', {
            antialias: false, alpha: false, failIfMajorPerformanceCaveat: true
        });
        if (!gl) throw Error('Hardware-capable WebGL2 is unavailable');
        const debug = gl.getExtension('WEBGL_debug_renderer_info');
        console.log('360 benchmark: WebGL renderer=' +
            gl.getParameter(debug ? debug.UNMASKED_RENDERER_WEBGL : gl.RENDERER));
        const layer = new XRWebGLLayer(session, gl);
        session.updateRenderState({ baseLayer: layer });
        const space = await session.requestReferenceSpace('local');
        const program = createProgram(gl);
        const rotation = gl.getUniformLocation(program, 'cameraRotation');
        const scale = gl.getUniformLocation(program, 'projectionScale');
        const texture = gl.createTexture();
        gl.bindTexture(gl.TEXTURE_2D, texture);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.REPEAT);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
        let videoFrame = 0;
        let uploadedFrame = -1;
        let callback = null;
        function nextVideoFrame() {
            videoFrame++;
            callback = video.requestVideoFrameCallback(nextVideoFrame);
        }
        if (video.requestVideoFrameCallback) callback = video.requestVideoFrameCallback(nextVideoFrame);
        cleanUp = () => {
            if (callback !== null) video.cancelVideoFrameCallback(callback);
            gl.deleteTexture(texture);
            gl.deleteProgram(program);
        };
        const downloadStarted = performance.now();
        const response = await fetch(sampleUrl, { signal: download.signal });
        if (!response.ok) throw Error('Sample download failed (HTTP ' + response.status + ')');
        const clip = await response.blob();
        if (activeSession !== session) return;
        console.log('360 benchmark: downloaded ' + clip.size + ' bytes in ' +
            ((performance.now() - downloadStarted) / 1000).toFixed(1) + ' seconds');
        videoUrl = URL.createObjectURL(clip);
        video.src = videoUrl;
        await video.play();
        if (activeSession !== session) return;
        video.addEventListener('error', () => {
            error = Error(video.error?.message || 'Video playback failed');
            if (activeSession === session) session.end();
        });
        main.hidden = true;
        canvas.hidden = false;
        exit.hidden = false;
        let started;
        let frames = 0;
        const matrix = new Float32Array(9);
        function render(time, frame) {
            try {
                gl.bindFramebuffer(gl.FRAMEBUFFER, layer.framebuffer);
                gl.disable(gl.DEPTH_TEST);
                gl.useProgram(program);
                if (!video.requestVideoFrameCallback) videoFrame = video.currentTime;
                if (video.readyState >= HTMLMediaElement.HAVE_CURRENT_DATA && videoFrame !== uploadedFrame) {
                    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, video);
                    if (gl.getError() !== gl.NO_ERROR) throw Error('Video texture upload failed');
                    uploadedFrame = videoFrame;
                }
                for (const view of frame.getViewerPose(space).views) {
                    const viewport = layer.getViewport(view);
                    gl.viewport(viewport.x, viewport.y, viewport.width, viewport.height);
                    const m = view.transform.matrix;
                    matrix.set([m[0], m[1], m[2], m[4], m[5], m[6], m[8], m[9], m[10]]);
                    gl.uniformMatrix3fv(rotation, false, matrix);
                    gl.uniform2f(scale, view.projectionMatrix[0], view.projectionMatrix[5]);
                    gl.drawArrays(gl.TRIANGLES, 0, 3);
                }
                started ??= time;
                frames++;
                if (time - started >= 8000) {
                    const quality = video.getVideoPlaybackQuality();
                    console.log('360 benchmark: ' + video.videoWidth + 'x' + video.videoHeight +
                        ' mediaSeconds=' + video.currentTime.toFixed(2) +
                        ' totalVideoFrames=' + quality.totalVideoFrames +
                        ' droppedVideoFrames=' + quality.droppedVideoFrames +
                        ' XR fps=' + (frames * 1000 / (time - started)).toFixed(1));
                    started = time;
                    frames = 0;
                }
                session.requestAnimationFrame(render);
            } catch (failure) {
                error = failure;
                session.end();
            }
        }
        session.requestAnimationFrame(render);
    } catch (failure) {
        if (download.signal.aborted) return;
        error = failure;
        if (session && activeSession === session) await session.end();
        else {
            video.pause();
            video.removeAttribute('src');
            video.load();
            play.disabled = false;
            report(failure.message);
        }
    }
}

play.addEventListener('click', start);
exit.addEventListener('click', () => activeSession?.end());
