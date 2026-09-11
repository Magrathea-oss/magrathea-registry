package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.RegistryV2DigestMismatchException;
import dev.magrathea.registry.application.RegistryV2Service;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.Arrays;
import java.util.List;

@RestController
public final class RegistryV2Controller {

    private static final String DISTRIBUTION_API_VERSION_HEADER = "Docker-Distribution-Api-Version";
    private static final String CONTENT_DIGEST_HEADER = "Docker-Content-Digest";
    private static final String LOCATION_HEADER = "Location";
    private static final String RANGE_HEADER = "Range";

    private final RegistryV2Service service;

    public RegistryV2Controller(RegistryV2Service service) {
        this.service = service;
    }

    @GetMapping(value = {"/v2", "/v2/"})
    public Mono<ResponseEntity<Void>> apiVersion() {
        return service.apiVersion()
            .map(version -> ResponseEntity.ok()
                .header(DISTRIBUTION_API_VERSION_HEADER, version)
                .build());
    }

    @GetMapping("/v2/{*path}")
    public Mono<ResponseEntity<Object>> get(@PathVariable String path,
            @RequestHeader(value = "Accept", required = false) String accept) {
        return Mono.defer(() -> {
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 2 && tail.get(0).equals("blobs")) {
                return service.readBlob(parsed.repositoryId(), parsed.imagePath(), tail.get(1))
                    .map(bytes -> ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .body((Object) bytes))
                    .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
            }
            if (tail.size() == 2 && tail.get(0).equals("manifests")) {
                return service.readManifest(parsed.repositoryId(), parsed.imagePath(), tail.get(1))
                    .flatMap(bytes -> service.manifestDigest(parsed.repositoryId(), parsed.imagePath(), tail.get(1))
                        .map(digest -> ResponseEntity.ok()
                            .header(CONTENT_DIGEST_HEADER, "sha256:" + digest.hex())
                            .contentType(MediaType.parseMediaType(firstAccepted(accept)))
                            .body((Object) bytes)))
                    .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
            }
            if (tail.size() == 2 && tail.get(0).equals("tags") && tail.get(1).equals("list")) {
                return service.listTags(parsed.repositoryId(), parsed.imagePath())
                    .map(tags -> ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_JSON)
                        .body((Object) new TagListResponse(tags)));
            }
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    @PostMapping("/v2/{*path}")
    public Mono<ResponseEntity<Object>> post(@PathVariable String path) {
        return Mono.defer(() -> {
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 2 && tail.get(0).equals("blobs") && tail.get(1).equals("uploads")) {
                return service.startUpload(parsed.repositoryId(), parsed.imagePath())
                    .map(uploadId -> ResponseEntity.status(HttpStatus.ACCEPTED)
                        .header(LOCATION_HEADER, "/v2/" + parsed.name() + "/blobs/uploads/" + uploadId)
                        .build());
            }
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    @PatchMapping("/v2/{*path}")
    public Mono<ResponseEntity<Object>> patch(@PathVariable String path, @RequestBody byte[] chunk) {
        return Mono.defer(() -> {
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 3 && tail.get(0).equals("blobs") && tail.get(1).equals("uploads")) {
                return service.appendChunk(tail.get(2), chunk)
                    .map(offset -> ResponseEntity.status(HttpStatus.ACCEPTED)
                        .header(RANGE_HEADER, "bytes=0-" + offset)
                        .header(LOCATION_HEADER, "/v2/" + parsed.name() + "/blobs/uploads/" + tail.get(2))
                        .build());
            }
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    @PutMapping("/v2/{*path}")
    public Mono<ResponseEntity<Object>> put(@PathVariable String path,
            @RequestBody(required = false) byte[] body,
            @RequestParam(required = false) String digest) {
        return Mono.defer(() -> {
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 3 && tail.get(0).equals("blobs") && tail.get(1).equals("uploads")) {
                return service.commitUpload(tail.get(2), digest, body)
                    .map(result -> ResponseEntity.status(HttpStatus.CREATED)
                        .header(CONTENT_DIGEST_HEADER, "sha256:" + result.digest().hex())
                        .build());
            }
            if (tail.size() == 2 && tail.get(0).equals("manifests")) {
                byte[] manifestBytes = body == null ? new byte[0] : body;
                return service.putManifest(parsed.repositoryId(), parsed.imagePath(), tail.get(1), manifestBytes)
                    .map(result -> ResponseEntity.status(HttpStatus.CREATED)
                        .header(CONTENT_DIGEST_HEADER, "sha256:" + result.digest().hex())
                        .build());
            }
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }).onErrorResume(RegistryV2DigestMismatchException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("DIGEST_MISMATCH", e.getMessage())))
        ).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    @RequestMapping(method = RequestMethod.HEAD, path = "/v2/{*path}")
    public Mono<ResponseEntity<Object>> head(@PathVariable String path) {
        return Mono.defer(() -> {
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 2 && tail.get(0).equals("blobs")) {
                return service.blobExists(parsed.repositoryId(), parsed.imagePath(), tail.get(1))
                    .map(exists -> exists
                        ? ResponseEntity.ok().build()
                        : ResponseEntity.status(HttpStatus.NOT_FOUND).build());
            }
            if (tail.size() == 2 && tail.get(0).equals("manifests")) {
                return service.manifestExists(parsed.repositoryId(), parsed.imagePath(), tail.get(1))
                    .map(exists -> exists
                        ? ResponseEntity.ok().build()
                        : ResponseEntity.status(HttpStatus.NOT_FOUND).build());
            }
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    private String firstAccepted(String accept) {
        if (accept == null || accept.isBlank()) {
            return MediaType.APPLICATION_JSON_VALUE;
        }
        for (String part : accept.split(",")) {
            String mediaType = part.trim();
            int semi = mediaType.indexOf(';');
            if (semi >= 0) {
                mediaType = mediaType.substring(0, semi).trim();
            }
            if (mediaType.isBlank() || mediaType.equals("*/*") || mediaType.equals("*")) {
                continue;
            }
            return mediaType;
        }
        return MediaType.APPLICATION_JSON_VALUE;
    }

    private NameAndTail parse(String path) {
        List<String> segments = Arrays.stream(path.split("/"))
            .filter(s -> !s.isBlank())
            .toList();
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("empty Registry V2 path");
        }
        int tailLen;
        if (segments.size() >= 3 && segments.get(segments.size() - 3).equals("blobs")
                && segments.get(segments.size() - 2).equals("uploads")) {
            tailLen = 3;
        } else if (segments.size() >= 2 && segments.get(segments.size() - 2).equals("blobs")
                && segments.get(segments.size() - 1).equals("uploads")) {
            tailLen = 2;
        } else if (segments.size() >= 2 && segments.get(segments.size() - 2).equals("blobs")) {
            tailLen = 2;
        } else if (segments.size() >= 2 && segments.get(segments.size() - 2).equals("manifests")) {
            tailLen = 2;
        } else if (segments.size() >= 2 && segments.get(segments.size() - 2).equals("tags")
                && segments.get(segments.size() - 1).equals("list")) {
            tailLen = 2;
        } else {
            throw new IllegalArgumentException("unsupported Registry V2 path: " + path);
        }
        List<String> nameSegments = segments.subList(0, segments.size() - tailLen);
        if (nameSegments.isEmpty()) {
            throw new IllegalArgumentException("missing repository name in Registry V2 path");
        }
        String repositoryId = nameSegments.get(0);
        String imagePath = String.join("/", nameSegments.subList(1, nameSegments.size()));
        String name = String.join("/", nameSegments);
        List<String> tail = segments.subList(segments.size() - tailLen, segments.size());
        return new NameAndTail(repositoryId, imagePath, name, tail);
    }

    private record NameAndTail(String repositoryId, String imagePath, String name, List<String> tail) { }

    private record TagListResponse(List<String> tags) { }
}
