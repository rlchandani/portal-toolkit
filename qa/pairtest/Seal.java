/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
import android.os.Looper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * For the emulator only. Writes made-up people and made-up learned facts the way the launcher keeps them: sealed with keys
 * of the Android Keystore. Started with app_process under the launcher's own user id, because the Keystore gives a key only
 * to the user id that made it. The launcher must be stopped. Its one word is a list: alias TAB plain file TAB sealed file.
 */
public final class Seal {
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private static final int TAG_BITS = 128;

    public static void main(String[] words) {
        String step = "start";
        int code = 1;
        try {
            Looper.prepareMainLooper();
            step = "an application context";                // the Keystore of Android 10 asks for one
            Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
            step = "the Keystore provider";
            Class.forName("android.security.keystore.AndroidKeyStoreProvider").getMethod("install").invoke(null);
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            List<String> list = Files.readAllLines(new File(words[0]).toPath(), StandardCharsets.UTF_8);
            for (String line : list) {
                String[] part = line.split("\t");
                step = "sealing " + part[2];
                byte[] plain = read(new File(part[1]));
                SecretKey key = key(store, part[0]);
                write(new File(part[2]), seal(key, plain));
                step = "opening again " + part[2];
                if (!Arrays.equals(plain, open(key, read(new File(part[2]))))) throw new IOException("other words came back");
            }
            System.out.println("SEALED " + list.size());
            code = 0;
        } catch (Throwable error) {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            System.out.println("NOT SEALED at " + step + ": " + cause);
        }
        System.out.flush();
        System.exit(code);
    }

    private static SecretKey key(KeyStore store, String alias) throws Exception {
        SecretKey there = (SecretKey) store.getKey(alias, null);
        if (there != null) return there;
        KeyGenerator maker = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        maker.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return maker.generateKey();
    }

    /** One byte 1, the length of the IV, the IV, then the sealed text with its tag. */
    private static byte[] seal(SecretKey key, byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance(TRANSFORM);
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(1);
        out.write(iv.length);
        out.write(iv);
        out.write(cipher.doFinal(plain));
        return out.toByteArray();
    }

    private static byte[] open(SecretKey key, byte[] sealed) throws Exception {
        int length = sealed[1];
        Cipher cipher = Cipher.getInstance(TRANSFORM);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, sealed, 2, length));
        return cipher.doFinal(sealed, 2 + length, sealed.length - 2 - length);
    }

    private static byte[] read(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] part = new byte[8192];
            for (int n = in.read(part); n >= 0; n = in.read(part)) out.write(part, 0, n);
            return out.toByteArray();
        }
    }

    private static void write(File file, byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
            out.getFD().sync();
        }
    }
}
