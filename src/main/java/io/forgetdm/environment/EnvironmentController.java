package io.forgetdm.environment;
import org.springframework.web.bind.annotation.*;
import java.util.List;
@RestController
@RequestMapping("/api/environments")
public class EnvironmentController {
    private final EnvironmentService service;
    public EnvironmentController(EnvironmentService service){this.service=service;}
    @GetMapping public List<EnvironmentService.Environment> list(){return service.list();}
    @GetMapping("/{id}") public EnvironmentService.Environment get(@PathVariable Long id){return service.get(id);}
    @PostMapping public EnvironmentService.Environment create(@RequestBody EnvironmentService.SaveRequest request){return service.save(null,request);}
    @PutMapping("/{id}") public EnvironmentService.Environment update(@PathVariable Long id,@RequestBody EnvironmentService.SaveRequest request){return service.save(id,request);}
}
