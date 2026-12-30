package com.insurepulse.knowledge;

import java.io.ByteArrayInputStream;
import java.util.UUID;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Component
class QuarantineStorage {
    private static final Logger log = LoggerFactory.getLogger(QuarantineStorage.class);
    private final MinioClient client;
    private final String bucket;

    QuarantineStorage(@Value("${insurepulse.storage.endpoint}") String endpoint,
                      @Value("${insurepulse.storage.bucket}") String bucket,
                      @Value("${insurepulse.storage.access-key}") String access,
                      @Value("${insurepulse.storage.secret-key}") String secret) {
        this.bucket = bucket;
        client = access.isBlank() || secret.isBlank() ? null
                : MinioClient.builder().endpoint(endpoint).credentials(access, secret).build();
        if (client != null) client.setTimeout(3000, 15000, 15000);
    }

    byte[] read(IngestQueue.Source source) throws Exception {
        return read(source.bucket(), source.key(), source.size());
    }

    byte[] read(String sourceBucket, String key, long size) throws Exception {
        if (client == null || !bucket.equals(sourceBucket)) {
            throw new IllegalStateException("Quarantine storage unavailable");
        }
        try (var stream = client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) {
            return stream.readNBytes(Math.toIntExact(size) + 1);
        }
    }

    record Location(String bucket, String key) {}

    Location put(UUID tenant, UUID document, Upload file) {
        if (client == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        String key = tenant + "/" + document + "/" + UUID.randomUUID();
        try {
            ensureBucket();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        try {
                            client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build());
                        } catch (Exception e) {
                            log.warn("Quarantine cleanup required for {} ({})", key, e.getClass().getSimpleName());
                        }
                    } else if (status == STATUS_UNKNOWN) {
                        log.warn("Check database commit before cleaning quarantine object {}", key);
                    }
                }
            });
            client.putObject(PutObjectArgs.builder().bucket(bucket).object(key)
                    .contentType("application/octet-stream")
                    .stream(new ByteArrayInputStream(file.bytes()), file.bytes().length, -1).build());
            return new Location(bucket, key);
        } catch (Exception e) {
            log.warn("Quarantine write failed ({})", e.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private void ensureBucket() throws Exception {
        if (client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) return;
        try {
            client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        } catch (ErrorResponseException e) {
            if (!"BucketAlreadyOwnedByYou".equals(e.errorResponse().code())) throw e;
        }
    }
}
