package ai.aeris.api.repository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import static ai.aeris.api.common.ApiErrors.BadRequest;

/**
 * Controlled evidence-file storage. Files live outside the repository under
 * generated UUID names, addressed only through validated relative references;
 * no path ever reaches the database or client unsanitized.
 */
@Component
public class EvidenceStore {
  public static final Map<String,String> IMAGING_TYPES = Map.of(
    "image/jpeg","jpg","image/png","png","application/dicom","dicom");
  public static final Map<String,String> AUDIO_TYPES = Map.of(
    "audio/wav","wav","audio/wave","wav","audio/x-wav","wav","audio/mpeg","mp3","audio/mp4","m4a","audio/x-m4a","m4a","audio/webm","webm");
  public static final Map<String,String> AVATAR_TYPES = Map.of(
    "image/jpeg","jpg","image/png","png","image/webp","webp");
  private final Path root;
  public EvidenceStore(@Value("${aeris.storage.dir:./storage}") String rootDir) {
    this.root = Path.of(rootDir).toAbsolutePath().normalize();
  }

  public String save(String kind, long encounterId, String contentType, MultipartFile file) throws IOException {
    String ext = IMAGING_TYPES.getOrDefault(contentType, AUDIO_TYPES.get(contentType));
    if (ext == null || !ext.matches("[a-z0-9]{2,5}")) throw new BadRequest("Unsupported file type");
    Path dir = root.resolve(kind).resolve(String.valueOf(encounterId)).normalize();
    if (!dir.startsWith(root)) throw new IllegalStateException("Storage path escaped the base directory");
    Files.createDirectories(dir);
    String name = UUID.randomUUID() + "." + ext;
    Path target = dir.resolve(name);
    try (var input = file.getInputStream()) { Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING); }
    return kind + "/" + encounterId + "/" + name;
  }

  /** Server-generated artifacts (model focus overlays): heatmaps/{encounterId}/{uuid}.{ext}. */
  public String saveBytes(String kind, long encounterId, String ext, byte[] bytes) throws IOException {
    if (!"heatmaps".equals(kind) || !ext.matches("[a-z0-9]{2,5}")) throw new IllegalArgumentException("Unsupported artifact");
    Path dir = root.resolve(kind).resolve(String.valueOf(encounterId)).normalize();
    if (!dir.startsWith(root)) throw new IllegalStateException("Storage path escaped the base directory");
    Files.createDirectories(dir);
    String name = UUID.randomUUID() + "." + ext;
    Files.write(dir.resolve(name), bytes);
    return kind + "/" + encounterId + "/" + name;
  }

  public Path resolve(String fileRef) {
    if (fileRef == null || !fileRef.matches("(imaging|audio|heatmaps)/[0-9]+/[a-f0-9-]{36}\\.[a-z0-9]{2,5}")) return null;
    Path target = root.resolve(fileRef).normalize();
    if (!target.startsWith(root)) return null;
    return target;
  }

  public static String contentTypeKey(MultipartFile file) {
    String contentType = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
    if (!IMAGING_TYPES.containsKey(contentType) && !AUDIO_TYPES.containsKey(contentType) && !AVATAR_TYPES.containsKey(contentType)) throw new BadRequest("Unsupported media content type");
    return contentType;
  }

  /** Profile pictures: avatars/{userId}/{uuid}.ext — replaces any previous picture. */
  public String saveAvatar(long userId, MultipartFile file) throws IOException {
    String contentType = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
    String ext = AVATAR_TYPES.get(contentType);
    if (ext == null) throw new BadRequest("Avatars must be JPEG, PNG or WebP");
    Path dir = root.resolve("avatars").resolve(String.valueOf(userId)).normalize();
    if (!dir.startsWith(root)) throw new IllegalStateException("Storage path escaped the base directory");
    Files.createDirectories(dir);
    String name = UUID.randomUUID() + "." + ext;
    Path target = dir.resolve(name);
    try (var input = file.getInputStream()) { Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING); }
    return "avatars/" + userId + "/" + name;
  }

  public Path resolveAny(String fileRef) {
    if (fileRef == null) return null;
    if (fileRef.matches("(imaging|audio)/[0-9]+/[a-f0-9-]{36}\\.[a-z0-9]{2,5}") || fileRef.matches("avatars/[0-9]+/[a-f0-9-]{36}\\.[a-z0-9]{2,5}")) {
      Path target = root.resolve(fileRef).normalize();
      if (!target.startsWith(root)) return null;
      return target;
    }
    return null;
  }
}
