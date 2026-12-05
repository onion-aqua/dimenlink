package com.campusshowcase.chat;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;

/** One owned CPU session; called on a managed worker thread, never on the render thread. */
public final class CampusOnnxBridge implements AutoCloseable {
    private final OrtEnvironment environment;
    private final OrtSession session;
    private boolean closed;

    public CampusOnnxBridge(String modelPath) throws Exception {
        environment = OrtEnvironment.getEnvironment();
        environment.setTelemetry(false);
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            session = environment.createSession(modelPath, options);
        }
        if (session.getInputNames().size() != 2 || !session.getInputNames().contains("input_ids") || !session.getInputNames().contains("attention_mask") || session.getOutputNames().size() != 1 || !session.getOutputNames().contains("sentence_embedding")) {
            session.close(); throw new IllegalArgumentException("Unexpected local memory model graph.");
        }
    }

    public synchronized float[] run(long[] ids, long[] mask, int batch, int length) throws Exception {
        if (closed) throw new IllegalStateException("Local memory session is closed.");
        if (batch < 1 || batch > 4 || length < 2 || length > 128 || ids.length != batch * length || mask.length != ids.length) throw new IllegalArgumentException("Invalid local memory tensor shape.");
        long[] shape = new long[] { batch, length };
        try (OnnxTensor input = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), shape);
             OnnxTensor attention = OnnxTensor.createTensor(environment, LongBuffer.wrap(mask), shape)) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("input_ids", input); inputs.put("attention_mask", attention);
            try (OrtSession.Result result = session.run(inputs)) {
                Object value = result.get("sentence_embedding").orElseThrow(() -> new IllegalStateException("Missing sentence embedding.")).getValue();
                if (!(value instanceof float[][])) throw new IllegalStateException("Embedding output type mismatch.");
                float[][] rows = (float[][])value;
                if (rows.length != batch) throw new IllegalStateException("Embedding output batch mismatch.");
                float[] flat = new float[batch * 512];
                for (int i = 0; i < batch; i++) {
                    if (rows[i].length != 512) throw new IllegalStateException("Embedding dimensions mismatch.");
                    System.arraycopy(rows[i], 0, flat, i * 512, 512);
                }
                return flat;
            }
        }
    }
    @Override public synchronized void close() throws Exception { if (!closed) { closed = true; session.close(); } }
}
