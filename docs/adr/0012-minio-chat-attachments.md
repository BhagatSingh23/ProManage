# ADR 0012: MinIO S3-Compatible Storage for Chat Attachments (Phase 3d)

Date: 2026-12-10
Status: Accepted (Reverses Phase 1 deferral in ADR 0002)

## Context

ADR 0002 deferred object storage from Phase 1 Docker Compose until chat attachment support was implemented in Phase 3d, noting that `minio/minio` repositories on Docker Hub were removed (`pull access denied`) and `quay.io/minio/minio` returned `401 Unauthorized` for anonymous pulls.

Phase 3d introduces file attachments in chat messages with a 10 MB per-file limit, strict MIME validation, and presigned upload/download URLs.

## Decisions

1. **Pinned Anonymously Pullable MinIO Image:**
   - Use Chainguard's MinIO image pinned by immutable SHA256 digest:
     `cgr.dev/chainguard/minio@sha256:f0c756e741c11dc1f85618403c28c39915cd5618ce41437aac80dfdfc4579d6d`.
   - Note: `minio/minio:RELEASE.2025-02-18T16-25-55Z` fails to pull anonymously (`repository does not exist`), so the Chainguard digest fulfills ADR 0002's requirement for an explicitly pinned, anonymously pullable MinIO image.

2. **Storage Abstraction (`AttachmentStorage` / `MinioAttachmentStorage`):**
   - Chat domain services (`ChatService`, `ChatAttachmentService`) depend only on `com.promanage.chat.AttachmentStorage`, never on `io.minio.*` types.
   - Operations: `generatePresignedUploadUrl`, `statObject`, `generatePresignedDownloadUrl`, `deleteObject`.

3. **Bucket Policy & Object Key Design:**
   - Single private bucket `promanage-attachments` (created if absent at startup; never public-read or public-write).
   - Unguessable object keys: `chat/{roomId}/{uploaderUserId}/{randomUuid}`. User-supplied filenames are stored only as sanitized metadata in MongoDB, never in object keys or filesystem paths.

4. **Internal vs. Presigned External Endpoint:**
   - Inside Docker Compose, the backend connects to `MINIO_ENDPOINT=http://minio:9000` for bucket initialization, `statObject`, and `removeObject`.
   - Presigned PUT and GET URLs are signed offline using a second `MinioClient` configured with explicit `region=us-east-1` and `MINIO_PRESIGN_ENDPOINT=http://127.0.0.1:9000` (or the public ingress URL in production) so the SigV4 `Host` header matches what the Flutter client sends.

5. **Validation, Ownership & Orphan Cleanup:**
   - Allowed MIME types: `image/png`, `image/jpeg`, `image/webp`, `application/pdf`, `text/plain`.
   - Maximum size: `10 MB` (`10485760` bytes).
   - Presign requests (`POST /api/v1/chats/{roomId}/attachments/presign`) require active `chat_members` membership and an `ACTIVE` (non-`READ_ONLY`) room, and record a `pending_attachments` document binding `(attachmentId, roomId, uploaderUserId, objectKey, expiresAt)`.
   - On message creation (`POST /api/v1/chats/{roomId}/messages`), the server inspects the uploaded object via `statObject`, verifies `sizeBytes <= 10 MB` and allowed `contentType`, verifies ownership and one-time consumption (`consumedAt == null`), and rejects expired/foreign/unbacked references.
   - Presigned PUT TTL: `10m`; Presigned GET TTL: `5m`. Deleted messages clear attachment metadata and never emit download URLs.
   - A scheduled cleanup job (`@Scheduled`) deletes expired unconsumed `pending_attachments` objects from MinIO.

6. **Migration Path:**
   - Because `AttachmentStorage` uses standard S3-compatible presigned URLs and metadata inspection, migrating to AWS S3, GCS S3-interop, or SeaweedFS requires only an alternate `AttachmentStorage` bean or endpoint/credential configuration change.
