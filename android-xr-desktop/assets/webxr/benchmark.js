'use strict';

// Immersive Web community Equirect Video sample, packed left/right in one frame.
const sampleUrl = 'https://d25a56pc18k0co.cloudfront.net/sloths_binaural_3840_180_3D-injected.mp4';
const play = document.querySelector('#play');
const exit = document.querySelector('#exit');
const canvas = document.querySelector('#output');
const main = document.querySelector('main');
const controls = document.querySelector('#video-controls');
const rewind = document.querySelector('#rewind');
const pause = document.querySelector('#pause');
const forward = document.querySelector('#forward');
const mute = document.querySelector('#mute');
const clock = document.querySelector('#video-time');
const preview = document.querySelector('#video-preview');
const video = preview.querySelector('video');
video.crossOrigin = 'anonymous';
video.playsInline = true;
video.muted = true;
video.preload = 'auto';
let activeSession, activeVideo;

function reportVideoMode(mode) {
    console.log('180 video: ' + mode + ' time=' + video.currentTime.toFixed(2)
        + ' paused=' + video.paused + ' muted=' + video.muted
        + ' canvasVisible=' + (canvas.isConnected && canvas.getBoundingClientRect().height > 0));
}

function report(message) {
    document.querySelector('#status').textContent = message;
    console.log('180 video: ' + message);
}

function formatTime(time) {
    if (!Number.isFinite(time)) return '--:--';
    const seconds = Math.floor(time);
    return Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0');
}

function refreshControls() {
    const video = activeVideo;
    const seekable = video && Number.isFinite(video.duration) && video.seekable.length > 0;
    rewind.disabled = !seekable || video.seeking;
    forward.disabled = rewind.disabled;
    pause.disabled = !video;
    const playLabel = video?.paused ? '播放' : '暂停';
    const muteLabel = video?.muted ? '打开声音' : '静音';
    if (pause.textContent !== playLabel) pause.textContent = playLabel;
    if (mute.textContent !== muteLabel) mute.textContent = muteLabel;
    const time = formatTime(video?.currentTime ?? 0) + ' / ' + formatTime(video?.duration)
        + (video?.seeking ? ' · 定位中' : '');
    if (clock.value !== time) clock.value = time;
}

function seek(offset) {
    const video = activeVideo;
    if (!video || video.seeking || !Number.isFinite(video.duration) || !video.seekable.length) return;
    const from = video.currentTime;
    const to = Math.min(video.duration, Math.max(0, from + offset));
    if (to === from) return;
    video.currentTime = to;
    console.log('180 video: seek ' + (offset > 0 ? '+' : '') + offset
        + ' from=' + from.toFixed(2) + ' to=' + to.toFixed(2));
    refreshControls();
}

function resumePlayback() {
    const video = activeVideo;
    video?.play().catch(error => {
        if (activeVideo === video) report(error.message);
    });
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
            uniform float eyeIndex;
            uniform float halfTexel;
            out vec4 pixel;
            void main() {
                vec3 direction = normalize(cameraRotation * vec3(screen / projectionScale, -1.0));
                if (direction.z >= 0.0) {
                    pixel = vec4(0.0, 0.0, 0.0, 1.0);
                    return;
                }
                float u = atan(direction.x, -direction.z) / 3.1415927 + 0.5;
                vec2 uv = vec2(eyeIndex * 0.5 + clamp(u * 0.5, halfTexel, 0.5 - halfTexel),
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
    const firstPlayback = !video.getAttribute('src') || video.error;
    try {
        session = await navigator.xr.requestSession('immersive-vr');
        activeSession = session;
        session.addEventListener('end', () => {
            activeSession = null;
            cleanUp?.();
            preview.hidden = activeVideo !== video;
            canvas.hidden = true;
            controls.hidden = true;
            main.hidden = false;
            play.disabled = false;
            reportVideoMode('mono');
            report(error ? error.message : '已退出 VR');
        }, { once: true });
        report('正在连接社区视频…');
        const gl = canvas.getContext('webgl2', {
            antialias: false, alpha: false, failIfMajorPerformanceCaveat: true
        });
        if (!gl) throw Error('Hardware-capable WebGL2 is unavailable');
        const debug = gl.getExtension('WEBGL_debug_renderer_info');
        const renderer = gl.getParameter(debug ? debug.UNMASKED_RENDERER_WEBGL : gl.RENDERER);
        console.log('180 video: WebGL renderer=' + renderer);
        const layer = new XRWebGLLayer(session, gl, {
            framebufferScaleFactor: /swiftshader|llvmpipe/i.test(renderer) ? 0.5 : 1
        });
        session.updateRenderState({ baseLayer: layer });
        const space = await session.requestReferenceSpace('local');
        const program = createProgram(gl);
        const rotation = gl.getUniformLocation(program, 'cameraRotation');
        const scale = gl.getUniformLocation(program, 'projectionScale');
        const eye = gl.getUniformLocation(program, 'eyeIndex');
        const halfTexel = gl.getUniformLocation(program, 'halfTexel');
        const texture = gl.createTexture();
        gl.bindTexture(gl.TEXTURE_2D, texture);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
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
        const events = new AbortController();
        const disposeRendering = cleanUp;
        cleanUp = () => {
            events.abort();
            disposeRendering();
        };
        video.addEventListener('error', () => {
            error = Error(video.error?.message || 'Video playback failed');
            if (activeSession === session) session.end();
        }, {signal: events.signal});
        activeVideo = video;
        controls.hidden = false;
        refreshControls();
        if (firstPlayback) {
            video.src = sampleUrl;
            await video.play();
        }
        if (activeSession !== session) return;
        main.hidden = true;
        canvas.hidden = false;
        reportVideoMode('stereo');
        let started;
        let frames = 0;
        let textureWidth = 0;
        const matrix = new Float32Array(9);
        // The compositor stretches the SBS framebuffer to the WebView. Use the displayed
        // eye aspect for the video projection, including when the framebuffer is downscaled.
        const eyeAspect = window.innerWidth / (2 * window.innerHeight);
        function render(time, frame) {
            try {
                gl.bindFramebuffer(gl.FRAMEBUFFER, layer.framebuffer);
                gl.disable(gl.DEPTH_TEST);
                gl.useProgram(program);
                if (!video.requestVideoFrameCallback) videoFrame = video.currentTime;
                if (video.readyState >= HTMLMediaElement.HAVE_CURRENT_DATA && videoFrame !== uploadedFrame) {
                    if (!textureWidth) {
                        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, video);
                        if (gl.getError() !== gl.NO_ERROR) throw Error('Video texture upload failed');
                        textureWidth = video.videoWidth;
                        gl.uniform1f(halfTexel, 0.5 / textureWidth);
                        console.log('180 video: first SBS frame ' + textureWidth + 'x' + video.videoHeight);
                    } else {
                        gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, gl.RGBA, gl.UNSIGNED_BYTE, video);
                    }
                    uploadedFrame = videoFrame;
                }
                for (const view of frame.getViewerPose(space).views) {
                    const viewport = layer.getViewport(view);
                    gl.viewport(viewport.x, viewport.y, viewport.width, viewport.height);
                    const m = view.transform.matrix;
                    matrix.set([m[0], m[1], m[2], m[4], m[5], m[6], m[8], m[9], m[10]]);
                    gl.uniformMatrix3fv(rotation, false, matrix);
                    const verticalScale = view.projectionMatrix[5];
                    gl.uniform2f(scale, verticalScale / eyeAspect, verticalScale);
                    gl.uniform1f(eye, view.eye === 'left' ? 0 : 1);
                    gl.drawArrays(gl.TRIANGLES, 0, 3);
                }
                started ??= time;
                frames++;
                if (time - started >= 8000) {
                    const quality = video.getVideoPlaybackQuality();
                    console.log('180 video: ' + video.videoWidth + 'x' + video.videoHeight +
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
        if (session && activeSession !== session) return;
        error = failure;
        if (session && activeSession === session) await session.end();
        else {
            play.disabled = false;
            report(failure.message);
        }
    }
}

for (const event of ['loadedmetadata', 'progress', 'timeupdate', 'volumechange', 'ended', 'seeking', 'seeked']) {
    video.addEventListener(event, refreshControls);
}
video.addEventListener('seeked', () =>
    console.log('180 video: seek complete time=' + video.currentTime.toFixed(2)));
for (const event of ['playing', 'pause']) {
    video.addEventListener(event, () => {
        console.log('180 video: ' + (event === 'pause' ? 'paused' : event) + ' time=' + video.currentTime.toFixed(2));
        refreshControls();
    });
}

play.addEventListener('click', start);
rewind.addEventListener('click', () => seek(-15));
forward.addEventListener('click', () => seek(15));
pause.addEventListener('click', () => {
    if (activeVideo?.paused) resumePlayback();
    else activeVideo?.pause();
});
mute.addEventListener('click', () => {
    if (activeVideo) activeVideo.muted = !activeVideo.muted;
});
exit.addEventListener('click', () => activeSession?.end());

// The Android control panel is attached only while this page owns a video.
window.xrDeskVideo = {
    state() {
        const video = activeVideo;
        if (!video) return null;
        return {
            paused: video.paused,
            position: video.currentTime,
            duration: Number.isFinite(video.duration) ? video.duration : 0,
            seekable: !!video.seekable.length
        };
    },
    command(action, value) {
        const video = activeVideo;
        if (!video) return;
        if (action === 'play') resumePlayback();
        else if (action === 'pause') video.pause();
        else if (action === 'relative' && Number.isFinite(value)) seek(value);
        else if (action === 'absolute' && Number.isFinite(value)) seek(value - video.currentTime);
    }
};
