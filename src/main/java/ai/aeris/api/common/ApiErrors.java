package ai.aeris.api.common;

import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiErrors {
  public static class BadRequest extends RuntimeException { public BadRequest(String message) { super(message); } }
  public static class NotFound extends RuntimeException { public NotFound() { super("Resource unavailable"); } }
  public static class Conflict extends RuntimeException { public Conflict(String message) { super(message); } }

  @ExceptionHandler(BadRequest.class) ResponseEntity<?> bad(BadRequest e) { return ResponseEntity.badRequest().body(Map.of("error",e.getMessage())); }
  @ExceptionHandler(NotFound.class) ResponseEntity<?> missing(NotFound e) { return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error",e.getMessage())); }
  @ExceptionHandler(Conflict.class) ResponseEntity<?> conflict(Conflict e) { return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error",e.getMessage())); }
  @ExceptionHandler(DuplicateKeyException.class) ResponseEntity<?> duplicate() { return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error","Resource conflict")); }
  @ExceptionHandler(MethodArgumentNotValidException.class) ResponseEntity<?> validation(MethodArgumentNotValidException e) { return ResponseEntity.badRequest().body(Map.of("error","Validation failed","fields",e.getBindingResult().getFieldErrors().stream().map(f->f.getField()).distinct().toList())); }
}
