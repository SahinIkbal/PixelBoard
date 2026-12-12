package com.akshaykadam.pixelboard.extension.rambler;

import com.google.protobuf.CodedInputStream;
import com.google.protobuf.CodedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.BiConsumer;
import okio.BufferedSink;
import okio.BufferedSource;

/** The streaming subset of google/cloud/speech/v1/cloud_speech.proto. */
final class DeepgramGrpc {
    interface Writer { void write(CodedOutputStream out) throws IOException; }

    static byte[] encode(Writer writer) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CodedOutputStream out = CodedOutputStream.newInstance(bytes);
        writer.write(out);
        out.flush();
        return bytes.toByteArray();
    }

    static byte[] config(String language) throws IOException {
        byte[] recognition = encode(out -> {
            out.writeEnum(1, 1); // LINEAR16
            out.writeInt32(2, 16000);
            out.writeString(3, language);
            out.writeBool(11, true);
        });
        byte[] streaming = encode(out -> {
            out.writeByteArray(1, recognition);
            out.writeBool(3, true); // interim_results
        });
        return encode(out -> out.writeByteArray(1, streaming));
    }

    static void frame(BufferedSink sink, byte[] body) throws IOException {
        sink.writeByte(0).writeInt(body.length).write(body).flush();
    }

    static void read(BufferedSource source, BiConsumer<String, Boolean> consumer) throws IOException {
        while (!source.exhausted()) {
            if (source.readByte() != 0) throw new IOException("Unsupported compression");
            int size = source.readInt();
            if (size < 0 || size > 1024 * 1024) throw new IOException("Invalid response length");
            CodedInputStream message = CodedInputStream.newInstance(source.readByteArray(size));
            StringBuilder partial = new StringBuilder();
            for (int tag; (tag = message.readTag()) != 0;) {
                if (tag == 10) throw new IOException("Speech service error");
                if (tag != 18) { message.skipField(tag); continue; }
                CodedInputStream result = CodedInputStream.newInstance(message.readByteArray());
                String text = null;
                boolean done = false;
                for (int field; (field = result.readTag()) != 0;) {
                    if (field == 10 && text == null) {
                        CodedInputStream alternative = CodedInputStream.newInstance(result.readByteArray());
                        for (int key; (key = alternative.readTag()) != 0;) {
                            if (key == 10) text = alternative.readStringRequireUtf8();
                            else alternative.skipField(key);
                        }
                    } else if (field == 16) done = result.readBool();
                    else result.skipField(field);
                }
                if (text == null) continue;
                if (done) consumer.accept(text, true);
                else partial.append(text).append(' ');
            }
            if (partial.length() > 0) consumer.accept(partial.toString(), false);
        }
    }
}
