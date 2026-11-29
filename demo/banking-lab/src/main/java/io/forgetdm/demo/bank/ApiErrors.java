package io.forgetdm.demo.bank;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import java.util.Map;

@RestControllerAdvice
public class ApiErrors {
    public static class Problem extends RuntimeException {
        public final int status;
        public Problem(int status, String message) { super(message); this.status=status; }
    }
    @ExceptionHandler(Problem.class) ResponseEntity<?> problem(Problem p) { return ResponseEntity.status(p.status).body(Map.of("error",p.getMessage())); }
    @ExceptionHandler({IllegalArgumentException.class, org.springframework.http.converter.HttpMessageNotReadableException.class})
    ResponseEntity<?> invalid(Exception p) { return ResponseEntity.badRequest().body(Map.of("error","Invalid request. Check the required fields and supported values.")); }
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    ResponseEntity<?> conflict(Exception p) { return ResponseEntity.status(409).body(Map.of("error","Data constraint failed; the transaction was rolled back.")); }
}
