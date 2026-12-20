package com.xrdesk;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.os.Parcel;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** A single GPU output on the glasses. Each client may have a mono and an SBS producer. */
final class RuntimeStereoOutput implements GLSurfaceView.Renderer {
    static final int EYE_WIDTH = 1920;
    static final int EYE_HEIGHT = 1080;

    private static final String PRECISION = "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
            + "precision highp float;\n#else\nprecision mediump float;\n#endif\n";
    private static final String VERTEX = PRECISION + "attribute vec2 position; attribute vec2 uv;"
            + "uniform mat4 transform; uniform vec2 crop; varying vec2 coord;"
            + "void main() { gl_Position = vec4(position, 0., 1.);"
            + "coord = (transform * vec4(uv.x * crop.x + crop.y, uv.y, 0., 1.)).xy; }";
    private static final String FRAGMENT = "#extension GL_OES_EGL_image_external : require\n"
            + PRECISION + "uniform samplerExternalOES frame; varying vec2 coord;"
            + "void main() { gl_FragColor = texture2D(frame, coord); }";
    private static final int EXTERNAL = GLES11Ext.GL_TEXTURE_EXTERNAL_OES;

    private final GLSurfaceView view;
    private final List<Input> inputs = new ArrayList<>();
    private final List<Integer> retiredTextures = new ArrayList<>();
    private final FloatBuffer quad = ByteBuffer.allocateDirect(16 * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final Consumer<RuntimeStereoOutput> inputsInvalidated;
    private volatile Input requested;
    private Input displayed;
    private Input heldFrame;
    private int program;
    private int position;
    private int uv;
    private int transform;
    private int crop;
    private int width;
    private int height;
    private boolean contextCreated;
    private boolean closed;

    static final class Input {
        final boolean stereo;
        final AtomicBoolean pending = new AtomicBoolean();
        final float[] matrix = new float[16];
        SurfaceTexture texture;
        Surface producer;
        int name;
        boolean hasFrame;
        volatile boolean frozen;
        volatile boolean released;

        Input(boolean stereo) { this.stereo = stereo; }

        synchronized Surface copySurface() {
            if (producer == null || released) return null;
            // Binder can release its return value. Keep a separate wrapper for the server.
            Parcel parcel = Parcel.obtain();
            try {
                producer.writeToParcel(parcel, 0);
                parcel.setDataPosition(0);
                return Surface.CREATOR.createFromParcel(parcel);
            } finally {
                parcel.recycle();
            }
        }

        synchronized void destroy() {
            released = true;
            if (producer != null) producer.release();
            if (texture != null) texture.release();
        }
    }

    RuntimeStereoOutput(Context context, Consumer<RuntimeStereoOutput> inputsInvalidated) {
        this.inputsInvalidated = inputsInvalidated;
        quad.put(new float[]{
                // Position (x, y), texture coordinates (u, v).
                -1, -1, 0, 0,
                 1, -1, 1, 0,
                -1,  1, 0, 1,
                 1,  1, 1, 1,
        }).rewind();
        view = new GLSurfaceView(context);
        view.setEGLContextClientVersion(2);
        view.setPreserveEGLContextOnPause(true);
        view.setRenderer(this);
        view.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
    }

    GLSurfaceView view() { return view; }

    synchronized Input createInput(boolean stereo) {
        if (closed) return null;
        Input input = new Input(stereo);
        inputs.add(input);
        view.requestRender();
        return input;
    }

    synchronized void remove(Input input) {
        if (input == null || !inputs.remove(input)) return;
        if (requested == input) requested = null;
        if (displayed == input && input.hasFrame) heldFrame = input;
        else retire(input);
        view.requestRender();
    }

    private void retire(Input input) {
        input.destroy();
        if (input.name != 0) retiredTextures.add(input.name);
    }

    void present(Input input) {
        requested = input;
        view.requestRender();
    }

    synchronized void freeze(Input input, boolean frozen) {
        input.frozen = frozen;
        if (!frozen) view.requestRender();
    }

    synchronized void close() {
        if (closed) return;
        closed = true;
        for (Input input : inputs) input.destroy();
        inputs.clear();
        if (heldFrame != null) heldFrame.destroy();
        heldFrame = null;
        requested = null;
    }

    @Override public synchronized void onSurfaceCreated(GL10 unused, EGLConfig config) {
        if (contextCreated) {
            for (Input input : inputs) input.destroy();
            inputs.clear();
            if (heldFrame != null) heldFrame.destroy();
            heldFrame = null;
            retiredTextures.clear();
            requested = null;
            displayed = null;
            inputsInvalidated.accept(this);
        }
        contextCreated = true;
        program = GLES20.glCreateProgram();
        int vertex = compile(GLES20.GL_VERTEX_SHADER, VERTEX);
        int fragment = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT);
        GLES20.glAttachShader(program, vertex);
        GLES20.glAttachShader(program, fragment);
        GLES20.glLinkProgram(program);
        GLES20.glDeleteShader(vertex);
        GLES20.glDeleteShader(fragment);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        if (status[0] == 0) throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
        position = GLES20.glGetAttribLocation(program, "position");
        uv = GLES20.glGetAttribLocation(program, "uv");
        transform = GLES20.glGetUniformLocation(program, "transform");
        crop = GLES20.glGetUniformLocation(program, "crop");
        GLES20.glClearColor(0, 0, 0, 1);
    }

    @Override public void onSurfaceChanged(GL10 unused, int width, int height) {
        this.width = width;
        this.height = height;
    }

    @Override public synchronized void onDrawFrame(GL10 unused) {
        if (!retiredTextures.isEmpty()) {
            int[] names = new int[retiredTextures.size()];
            for (int i = 0; i < names.length; i++) names[i] = retiredTextures.get(i);
            GLES20.glDeleteTextures(names.length, names, 0);
            retiredTextures.clear();
        }
        for (Input input : inputs) {
            synchronized (input) {
                if (input.texture == null) init(input);
                if (!input.frozen && input.pending.getAndSet(false)) {
                    input.texture.updateTexImage();
                    input.texture.getTransformMatrix(input.matrix);
                    input.hasFrame = true;
                }
            }
        }
        Input next = requested;
        // Keep the last complete frame until the newly selected producer has supplied a frame.
        if (next != null && next.hasFrame && displayed != next) {
            displayed = next;
            if (heldFrame != null) {
                retire(heldFrame);
                heldFrame = null;
            }
            android.util.Log.i(XrRuntimeService.TAG, "compositor frame selected stereo=" + next.stereo);
        }
        if (displayed == null || displayed.released) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            return;
        }
        // A full SBS frame covers every pixel. Clear only when aspect fitting leaves margins.
        if ((long) width * EYE_HEIGHT != 2L * height * EYE_WIDTH) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        }
        GLES20.glUseProgram(program);
        GLES20.glBindTexture(EXTERNAL, displayed.name);
        GLES20.glUniformMatrix4fv(transform, 1, false, displayed.matrix, 0);
        GLES20.glEnableVertexAttribArray(position);
        GLES20.glEnableVertexAttribArray(uv);
        quad.position(0);
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, quad);
        int eyeWidth = width / 2;
        float sampleWidth = displayed.stereo ? 0.5f : 1f;
        for (int eye = 0; eye < 2; eye++) {
            int areaWidth = eye == 0 ? eyeWidth : width - eyeWidth;
            int drawWidth = Math.min(areaWidth, Math.round(height * (EYE_WIDTH / (float) EYE_HEIGHT)));
            int drawHeight = Math.round(drawWidth * (EYE_HEIGHT / (float) EYE_WIDTH));
            GLES20.glViewport(eye * eyeWidth + (areaWidth - drawWidth) / 2,
                    (height - drawHeight) / 2, drawWidth, drawHeight);
            GLES20.glUniform2f(crop, sampleWidth, displayed.stereo ? eye * sampleWidth : 0f);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }
    }

    private void init(Input input) {
        int[] name = new int[1];
        GLES20.glGenTextures(1, name, 0);
        input.name = name[0];
        GLES20.glBindTexture(EXTERNAL, input.name);
        GLES20.glTexParameteri(EXTERNAL, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(EXTERNAL, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(EXTERNAL, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(EXTERNAL, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        input.texture = new SurfaceTexture(input.name);
        input.texture.setDefaultBufferSize(EYE_WIDTH * (input.stereo ? 2 : 1), EYE_HEIGHT);
        input.texture.setOnFrameAvailableListener(texture -> {
            input.pending.set(true);
            if (!input.frozen) view.requestRender();
        }, new android.os.Handler(android.os.Looper.getMainLooper()));
        input.producer = new Surface(input.texture);
    }

    private static int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) throw new IllegalStateException(GLES20.glGetShaderInfoLog(shader));
        return shader;
    }
}
