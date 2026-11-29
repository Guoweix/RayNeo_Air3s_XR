package com.xrdesk;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.bouncycastle.x509.X509V3CertificateGenerator;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Date;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.security.auth.x500.X500Principal;

/** The ADB identity is device-local and excluded from Android backups. */
final class WirelessAdbIdentity {
    private static final String KEY_ALIAS = "xrdesk_wireless_adb_v1";
    final PrivateKey privateKey;
    final X509Certificate certificate;

    private WirelessAdbIdentity(PrivateKey privateKey, X509Certificate certificate) {
        this.privateKey = privateKey;
        this.certificate = certificate;
    }

    static WirelessAdbIdentity load(Context context) throws Exception {
        AtomicFile file = new AtomicFile(new File(context.getNoBackupFilesDir(), "wireless-adb"));
        SecretKey wrappingKey = wrappingKey();
        if (file.getBaseFile().exists()) {
            byte[] envelope = file.readFully();
            if (envelope.length <= 12) throw new IllegalStateException("Incomplete ADB identity");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, wrappingKey,
                    new GCMParameterSpec(128, envelope, 0, 12));
            byte[] encoded = cipher.doFinal(envelope, 12, envelope.length - 12);
            try (DataInputStream payload = new DataInputStream(new ByteArrayInputStream(encoded))) {
                byte[] privateKey = new byte[payload.readUnsignedShort()];
                payload.readFully(privateKey);
                try {
                    return new WirelessAdbIdentity(
                            KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(privateKey)),
                            (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(payload));
                } finally {
                    Arrays.fill(privateKey, (byte) 0);
                }
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        }

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        X509V3CertificateGenerator cert = new X509V3CertificateGenerator();
        X500Principal name = new X500Principal("CN=XR Desk");
        long now = System.currentTimeMillis();
        cert.setSerialNumber(new BigInteger(128, new SecureRandom()).setBit(127));
        cert.setIssuerDN(name);
        cert.setSubjectDN(name);
        cert.setNotBefore(new Date(now - TimeUnit.DAYS.toMillis(1)));
        cert.setNotAfter(new Date(now + TimeUnit.DAYS.toMillis(3650)));
        cert.setPublicKey(keys.getPublic());
        cert.setSignatureAlgorithm("SHA256withRSA");
        X509Certificate certificate = cert.generate(keys.getPrivate());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey);
        byte[] key = keys.getPrivate().getEncoded();
        byte[] certBytes = certificate.getEncoded();
        byte[] payload = new byte[2 + key.length + certBytes.length];
        payload[0] = (byte) (key.length >> 8);
        payload[1] = (byte) key.length;
        System.arraycopy(key, 0, payload, 2, key.length);
        System.arraycopy(certBytes, 0, payload, 2 + key.length, certBytes.length);
        try {
            byte[] encrypted = cipher.doFinal(payload);
            FileOutputStream output = file.startWrite();
            try {
                output.write(cipher.getIV());
                output.write(encrypted);
                file.finishWrite(output);
            } catch (Exception e) {
                file.failWrite(output);
                throw e;
            }
        } finally {
            Arrays.fill(key, (byte) 0);
            Arrays.fill(payload, (byte) 0);
        }
        return new WirelessAdbIdentity(keys.getPrivate(), certificate);
    }

    private static SecretKey wrappingKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(KEY_ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
