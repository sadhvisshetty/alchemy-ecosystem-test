package com.example.loanprocessing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;

@Service
public class EncryptionService {

    private static final String KEY_FILE = ConfigConstants.ENC_KEY_FILE;
    private static final String ALGO = "AES";
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private static final int GCM_TAG = 128;
    private static final int IV_SIZE = 12;
    private SecretKey secretKey;
    private final ObjectMapper mapper = new ObjectMapper();

    @PostConstruct
    public void init() throws Exception {
        File f = new File(KEY_FILE);
        if (!f.exists()) {
            KeyGenerator kg = KeyGenerator.getInstance(ALGO);
            kg.init(256);
            SecretKey key = kg.generateKey();
            byte[] encoded = key.getEncoded();
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(Base64.getEncoder().encode(encoded));
            }
            this.secretKey = key;
        } else {
            byte[] data = Files.readAllBytes(f.toPath());
            byte[] decoded = Base64.getDecoder().decode(data);
            this.secretKey = new SecretKeySpec(decoded, 0, decoded.length, ALGO);
        }
    }

    public String encryptPii(Map<String, Object> obj) {
        try {
            byte[] plain = mapper.writeValueAsBytes(obj);
            byte[] iv = new byte[IV_SIZE];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORM);
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG, iv);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, spec);
            byte[] cipherBytes = cipher.doFinal(plain);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(iv);
            out.write(cipherBytes);
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception e) {
            throw new RuntimeException("ENCRYPTION_ERROR", e);
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> decryptPii(String token) {
        try {
            byte[] data = Base64.getDecoder().decode(token);
            byte[] iv = new byte[IV_SIZE];
            System.arraycopy(data, 0, iv, 0, IV_SIZE);
            byte[] cipherBytes = new byte[data.length - IV_SIZE];
            System.arraycopy(data, IV_SIZE, cipherBytes, 0, cipherBytes.length);
            Cipher cipher = Cipher.getInstance(TRANSFORM);
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG, iv);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec);
            byte[] plain = cipher.doFinal(cipherBytes);
            return mapper.readValue(plain, Map.class);
        } catch (Exception e) {
            throw new RuntimeException("DECRYPTION_ERROR", e);
        }
    }
}