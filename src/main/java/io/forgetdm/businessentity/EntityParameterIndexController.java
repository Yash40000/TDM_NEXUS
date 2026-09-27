package io.forgetdm.businessentity;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController
@RequestMapping("/api/business-entities/{entityId}/parameter-index")
public class EntityParameterIndexController {
 private final EntityParameterIndexService service;
 private EntityParameterAcquisitionService acquisition;
 @org.springframework.beans.factory.annotation.Autowired public void setAcquisition(EntityParameterAcquisitionService acquisition){this.acquisition=acquisition;}
 public EntityParameterIndexController(EntityParameterIndexService service){this.service=service;}
 @GetMapping public Map<String,Object> options(@PathVariable Long entityId){return service.options(entityId);}
 @PutMapping public Object configure(@PathVariable Long entityId,@RequestBody List<EntityParameterIndexService.Field> fields){return service.configure(entityId,fields);}
 @PostMapping("/refresh") public Object refresh(@PathVariable Long entityId){return service.refresh(entityId);}
 @PostMapping("/count") public Object count(@PathVariable Long entityId,@RequestBody EntityParameterIndexService.Selection request){return service.select(entityId,request);}
 @GetMapping("/acquisitions") public Object acquisitions(@PathVariable Long entityId){return acquisition.history(entityId);}
 @PostMapping("/acquisitions") public Object acquire(@PathVariable Long entityId,@RequestBody EntityParameterAcquisitionService.Request request){return acquisition.submit(entityId,request);}
}
