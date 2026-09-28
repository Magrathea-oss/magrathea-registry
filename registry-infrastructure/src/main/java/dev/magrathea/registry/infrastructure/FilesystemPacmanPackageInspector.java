package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;
import dev.magrathea.registry.repositoryapplication.PacmanPackageInspector;
import dev.magrathea.registry.repositoryapplication.PacmanPackageInvalidException;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Pacman package inspector backed by bounded-memory filesystem spooling and maintained
 * Zstandard/tar readers.
 *
 * <p>The application supplies an already capacity-bounded stream. This adapter writes it
 * beneath the Registry data directory, parses only archive structure and {@code .PKGINFO}
 * through Apache Commons Compress and zstd-jni, and removes the inspection copy before
 * emitting either identity or failure. It never extracts archive paths and never invokes
 * an external process.</p>
 */
public final class FilesystemPacmanPackageInspector implements PacmanPackageInspector {

    private static final int MAX_PKGINFO_SIZE = 1024 * 1024;
    private final Path inspectionDirectory;

    public FilesystemPacmanPackageInspector(Path dataDirectory) {
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        inspectionDirectory = dataDirectory.toAbsolutePath().normalize().resolve("inspections");
        recoverBlocking();
    }

    @Override
    public Mono<PacmanPackageIdentity> inspect(Flux<ByteBuffer> packageContent) {
        Objects.requireNonNull(packageContent, "packageContent");
        return Mono.usingWhen(
            createInspectionFile(),
            file -> write(file, packageContent).then(inspectFile(file)),
            this::delete,
            (file, failure) -> delete(file),
            this::delete);
    }

    private Mono<Path> createInspectionFile() {
        return Mono.fromCallable(() -> {
            Files.createDirectories(inspectionDirectory);
            return Files.createTempFile(inspectionDirectory, "pacman-", ".pkg.tar.zst");
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private Mono<Void> write(Path file, Flux<ByteBuffer> content) {
        return Mono.usingWhen(
            Mono.fromCallable(() -> Files.newOutputStream(file,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING))
                .subscribeOn(Schedulers.boundedElastic()),
            output -> content.concatMap(chunk -> Mono.fromRunnable(() -> writeChunk(output, chunk))
                    .subscribeOn(Schedulers.boundedElastic()))
                .then(),
            this::close,
            (output, failure) -> close(output),
            this::close);
    }

    private Mono<PacmanPackageIdentity> inspectFile(Path file) {
        return Mono.fromCallable(() -> inspectBlocking(file))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private PacmanPackageIdentity inspectBlocking(Path file) {
        try (InputStream source = Files.newInputStream(file);
                ZstdCompressorInputStream zstd = new ZstdCompressorInputStream(source);
                TarArchiveInputStream archive = new TarArchiveInputStream(zstd)) {
            PacmanPackageIdentity identity = null;
            TarArchiveEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                if (!isPackageInfo(entry.getName())) {
                    continue;
                }
                if (identity != null) {
                    throw invalid("package contains more than one .PKGINFO document");
                }
                if (!entry.isFile()) {
                    throw invalid("package .PKGINFO entry is not a regular file");
                }
                long size = entry.getSize();
                if (size < 0L || size > MAX_PKGINFO_SIZE) {
                    throw invalid("package .PKGINFO exceeds the 1 MiB inspection bound");
                }
                byte[] content = archive.readNBytes(Math.toIntExact(size));
                if (content.length != size) {
                    throw invalid("package .PKGINFO is truncated");
                }
                identity = parsePackageInfo(content);
            }
            if (identity == null) {
                throw invalid("package contains no .PKGINFO document");
            }
            return identity;
        } catch (PacmanPackageInvalidException failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw new PacmanPackageInvalidException(
                "submitted content is not a readable Pacman .pkg.tar.zst archive", failure);
        }
    }

    private PacmanPackageIdentity parsePackageInfo(byte[] content) {
        String document;
        try {
            document = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException malformed) {
            throw new PacmanPackageInvalidException("package .PKGINFO is not valid UTF-8", malformed);
        }

        Map<String, String> required = new HashMap<>();
        for (String line : document.lines().toList()) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            int separator = line.indexOf('=');
            if (separator < 0) {
                continue;
            }
            String key = line.substring(0, separator).trim();
            if (!key.equals("pkgname") && !key.equals("pkgver") && !key.equals("arch")) {
                continue;
            }
            String value = line.substring(separator + 1).trim();
            if (required.putIfAbsent(key, value) != null) {
                throw invalid("package .PKGINFO repeats required field '" + key + "'");
            }
        }

        try {
            return new PacmanPackageIdentity(
                required.get("pkgname"), required.get("pkgver"), required.get("arch"));
        } catch (IllegalArgumentException invalidIdentity) {
            throw new PacmanPackageInvalidException(
                "package .PKGINFO has missing or unsafe identity fields", invalidIdentity);
        }
    }

    private boolean isPackageInfo(String entryName) {
        String normalized = entryName;
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized.equals(".PKGINFO");
    }

    private PacmanPackageInvalidException invalid(String message) {
        return new PacmanPackageInvalidException(message);
    }

    private void writeChunk(OutputStream output, ByteBuffer chunk) {
        byte[] bytes = new byte[chunk.remaining()];
        chunk.get(bytes);
        try {
            output.write(bytes);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private Mono<Void> close(OutputStream output) {
        return Mono.fromRunnable(() -> {
            try {
                output.close();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).subscribeOn(Schedulers.boundedElastic()).then();
    }

    private Mono<Void> delete(Path file) {
        return Mono.fromRunnable(() -> {
            try {
                Files.deleteIfExists(file);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).subscribeOn(Schedulers.boundedElastic()).then();
    }

    private void recoverBlocking() {
        if (!Files.isDirectory(inspectionDirectory)) {
            return;
        }
        try (Stream<Path> entries = Files.list(inspectionDirectory)) {
            for (Path entry : entries.toList()) {
                Files.deleteIfExists(entry);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
