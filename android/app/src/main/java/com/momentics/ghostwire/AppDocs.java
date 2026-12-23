package com.momentics.ghostwire;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

final class AppDocs {
    static final String REPOSITORY_URL = "https://github.com/PasaOpasen/GhostWire";
    static final String LATEST_RELEASE_URL =
            "https://github.com/PasaOpasen/GhostWire/releases/latest";

    private AppDocs() {
    }

    static String changelog(Context context) {
        try (InputStream input = context.getAssets().open("CHANGELOG.md")) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8.name()).trim();
        } catch (IOException error) {
            return "";
        }
    }
}
