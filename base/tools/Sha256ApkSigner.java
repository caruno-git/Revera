import com.android.apksig.ApkVerifier;
import com.android.apksig.KeyConfig;
import com.android.apksig.SigningCertificateLineage;
import com.android.apksig.apk.ApkUtils;
import com.android.apksig.internal.apk.ApkSigningBlockUtils;
import com.android.apksig.internal.apk.SignatureAlgorithm;
import com.android.apksig.internal.apk.v3.V3SchemeSigner;
import com.android.apksig.internal.util.Pair;
import com.android.apksig.util.DataSources;
import com.android.apksig.util.RunnablesExecutor;

import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/**
 * Final signing pass for the RSA-4096 rotated signer. apksigner automatically selects SHA-512
 * for that key; affected devices reject its content digest. Use apksig's explicit SHA-256
 * algorithm instead, retaining the existing v2/v3.0 blocks, certificate and rotation proof.
 * Uses internal apksig APIs from the pinned Android build-tools 37.0.0 distribution.
 */
class Sha256ApkSigner {
    private static final int V31 = 0x1b93ad61;
    private static final int PADDING = ApkSigningBlockUtils.VERITY_PADDING_BLOCK_ID;

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static void verify(Path apk) throws Exception {
        var result = new ApkVerifier.Builder(apk.toFile()).build().verify();
        require(result.isVerified() && result.isVerifiedUsingV3Scheme()
                && result.isVerifiedUsingV31Scheme(), "Invalid rotated APK signature: " + result.getErrors());
    }

    // Signed metadata after the digest sequence: certificates, SDK range and rotation attributes.
    private static ByteBuffer metadata(byte[] block) throws Exception {
        var signers = ApkSigningBlockUtils.getApkSignatureBlockSigners(block);
        require(signers.size() == 1, "Expected one v3.1 signer");
        var signer = ByteBuffer.wrap(signers.get(0).getSecond()).order(ByteOrder.LITTLE_ENDIAN);
        var signed = ApkSigningBlockUtils.getLengthPrefixedSlice(signer);
        ApkSigningBlockUtils.getLengthPrefixedSlice(signed);
        return signed;
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 3, "Usage: Sha256ApkSigner.java APK KEYSTORE_PROPERTIES LINEAGE");
        Path apk = Path.of(args[0]);
        Path propertiesPath = Path.of(args[1]);
        verify(apk);
        var properties = new Properties();
        try (var in = Files.newInputStream(propertiesPath)) { properties.load(in); }
        var store = KeyStore.getInstance(KeyStore.getDefaultType());
        try (var in = Files.newInputStream(propertiesPath.getParent().resolve(properties.getProperty("storeFile")))) {
            store.load(in, properties.getProperty("storePassword").toCharArray());
        }
        String alias = properties.getProperty("keyAlias");
        var certificate = (X509Certificate) store.getCertificate(alias);
        var config = new ApkSigningBlockUtils.SignerConfig();
        config.keyConfig = new KeyConfig.Jca((PrivateKey) store.getKey(alias,
                properties.getProperty("keyPassword").toCharArray()));
        config.certificates = List.of(certificate);
        config.signatureAlgorithms = List.of(SignatureAlgorithm.RSA_PKCS1_V1_5_WITH_SHA256);
        config.minSdkVersion = 33;
        config.maxSdkVersion = Integer.MAX_VALUE;
        config.signingCertificateLineage = SigningCertificateLineage.readFromFile(Path.of(args[2]).toFile());

        long start;
        byte[] replacement;
        try (var file = new RandomAccessFile(apk.toFile(), "r")) {
            var source = DataSources.asDataSource(file);
            var zip = ApkUtils.findZipSections(source);
            var block = ApkUtils.findApkSigningBlock(source, zip);
            start = block.getStartOffset();
            var blocks = ApkSigningBlockUtils.getApkSignatureBlocks(block.getContents());
            var original = blocks.stream().filter(p -> p.getSecond() == V31).toList();
            require(original.size() == 1, "Expected one v3.1 block");
            var signers = ApkSigningBlockUtils.getApkSignatureBlockSigners(original.get(0).getFirst());
            require(signers.size() == 1 && Arrays.equals(certificate.getEncoded(),
                    signers.get(0).getFirst().get(0).getEncoded()), "Release key does not match APK signer");

            var before = source.slice(0, start);
            var central = source.slice(zip.getZipCentralDirectoryOffset(), zip.getZipCentralDirectorySizeBytes());
            var eocd = zip.getZipEndOfCentralDirectory();
            ApkUtils.setZipEocdCentralDirectoryOffset(eocd, start);
            var generated = new V3SchemeSigner.Builder(before, central, DataSources.asDataSource(eocd), List.of(config))
                    .setBlockId(V31).setRunnablesExecutor(RunnablesExecutor.SINGLE_THREADED)
                    .build().generateApkSignatureSchemeV3BlockAndDigests().signingSchemeBlock;
            require(metadata(original.get(0).getFirst()).equals(metadata(generated.getFirst())),
                    "Refusing to change certificates, SDK range or rotation attributes");
            int difference = original.get(0).getFirst().length - generated.getFirst().length;
            require(blocks.stream().filter(p -> p.getSecond() == PADDING).count() == 1,
                    "Expected one signing-block padding entry");
            var updated = new ArrayList<Pair<byte[], Integer>>();
            for (var entry : blocks) {
                if (entry.getSecond() == V31) {
                    updated.add(generated);
                } else if (entry.getSecond() == PADDING) {
                    byte[] padding = entry.getFirst();
                    require(Arrays.equals(padding, new byte[padding.length]), "Nonzero signing-block padding");
                    require(padding.length + difference >= 0, "Insufficient signing-block padding");
                    updated.add(Pair.of(new byte[padding.length + difference], PADDING));
                } else {
                    updated.add(entry);
                }
            }
            replacement = ApkSigningBlockUtils.generateApkSigningBlock(updated);
            require(replacement.length == block.getContents().size(), "Signing block size changed");
        }

        // Only the signing block changes. Verify a temporary copy before replacing the input.
        Path temporary = Files.createTempFile(apk.toAbsolutePath().getParent(), "sha256-", ".tmp");
        try {
            Files.copy(apk, temporary, StandardCopyOption.REPLACE_EXISTING);
            try (var file = new RandomAccessFile(temporary.toFile(), "rw")) {
                file.seek(start);
                file.write(replacement);
            }
            verify(temporary);
            Files.move(temporary, apk, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        System.out.println("Verified SHA-256 v3.1 signature with original certificate and lineage: " + apk.getFileName());
    }
}
