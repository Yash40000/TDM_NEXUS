package io.forgetdm.selfservicedata;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/self-service/data-recipes")
public class DataRecipeController {
    public record RunRequest(String requestKey) {}
    private final DataRecipeService recipes;
    public DataRecipeController(DataRecipeService recipes) { this.recipes = recipes; }

    @PostMapping("/compile") public ResponseEntity<?> compile(@RequestBody DataRecipeService.Request request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(recipes.compile(request));
    }
    @GetMapping("/compilations/{id}") public ResponseEntity<?> compilation(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(recipes.compilation(id));
    }
    @GetMapping("/compilations/{id}/run") public ResponseEntity<?> runForCompilation(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(recipes.runForCompilation(id));
    }
    @PostMapping("/compilations/{id}/runs") public ResponseEntity<?> run(@PathVariable String id, @RequestBody RunRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(recipes.run(id, request.requestKey()));
    }
    @GetMapping("/runs/{id}") public ResponseEntity<?> receipt(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(recipes.receipt(id));
    }
    @PostMapping("/runs/{id}/launch") public ResponseEntity<?> launch(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(recipes.launchSetup(id));
    }
}
