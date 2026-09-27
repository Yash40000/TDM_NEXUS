package io.forgetdm.tasks;
import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/tasks")
public class UnifiedTaskController {
 private final UnifiedTaskService service;
 private LegacyTaskService legacy;
 @org.springframework.beans.factory.annotation.Autowired public void setLegacy(LegacyTaskService legacy){this.legacy=legacy;}
 private TaskRecoveryService recovery;
 @org.springframework.beans.factory.annotation.Autowired public void setRecovery(TaskRecoveryService recovery){this.recovery=recovery;}
 public UnifiedTaskController(UnifiedTaskService service){this.service=service;}
 @GetMapping public Object list(){return service.list();}
 @GetMapping("/catalog") public Object catalog(){return legacy.catalog();}
 @PostMapping("/adopt") public Object adopt(@RequestBody UnifiedTaskService.SaveRequest r){return legacy.adopt(r);}
 @PostMapping("/{id}/import-history") public Object importHistory(@PathVariable String id){return legacy.migrateHistory(id);}
 @GetMapping("/{id}/runs/{run}/recovery") public Object recoveryHistory(@PathVariable String id,@PathVariable String run){return recovery.history(id,run);}
 @PostMapping("/{id}/runs/{run}/recovery") public Object recover(@PathVariable String id,@PathVariable String run,@RequestBody TaskRecoveryService.Resolution r){return recovery.close(id,run,r);}
 @GetMapping("/{id}") public Object get(@PathVariable String id){return service.get(id);}
 @PostMapping public Object create(@RequestBody UnifiedTaskService.SaveRequest r){return service.save(null,r);}
 @PutMapping("/{id}") public Object update(@PathVariable String id,@RequestBody UnifiedTaskService.SaveRequest r){return service.save(id,r);}
 @PostMapping("/{id}/runs") public Object run(@PathVariable String id,@RequestBody UnifiedTaskService.RunRequest r){return service.run(id,r);}
 @GetMapping("/{id}/runs") public Object history(@PathVariable String id,@RequestParam(defaultValue="0") int offset){return service.history(id,offset);}
 @GetMapping("/{id}/runs/{run}") public Object runDetail(@PathVariable String id,@PathVariable String run){return service.runDetail(id,run);}
 @GetMapping("/{id}/runs/{run}/download") public org.springframework.http.ResponseEntity<byte[]> download(@PathVariable String id,@PathVariable String run){
  byte[] bytes=service.download(id,run);
  return org.springframework.http.ResponseEntity.ok().contentType(org.springframework.http.MediaType.APPLICATION_JSON)
   .header("Content-Disposition","attachment; filename=\"scenara-task-"+java.util.UUID.fromString(run)+".json\"")
   .header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").body(bytes);
 }
 @PostMapping("/{id}/runs/{run}/refresh") public Object refresh(@PathVariable String id,@PathVariable String run){service.runDetail(id,run);service.refreshRun(run);return service.runDetail(id,run);}
}
