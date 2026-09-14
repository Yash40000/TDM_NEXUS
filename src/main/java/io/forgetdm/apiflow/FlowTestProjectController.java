package io.forgetdm.apiflow;

import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Immutable reviewed starter projects. Never executes uploaded code in the Forge server. */
@RestController
@RequestMapping("/api/api-flows/test-projects")
public class FlowTestProjectController {
    private record Template(String id,String name,String category,String description,List<String> files) {}
    private static final List<Template> TEMPLATES=List.of(
        new Template("playwright","Playwright","UI + API","Data-driven browser and read-only API assertions, failure screenshots, traces and JUnit reports.",List.of("package.json","playwright.config.ts","cases.json","tests/contracts.spec.ts")),
        new Template("webdriverio","WebdriverIO","UI","Reusable browser checks with Mocha, a single worker and JUnit reports.",List.of("package.json","wdio.conf.js","cases.json","tests/browser.js")),
        new Template("selenium-java","Selenium Java","UI + Grid","JUnit browser assertions against an explicitly configured Selenium Grid.",List.of("pom.xml","cases.properties","src/test/java/ForgeBrowserTest.java")),
        new Template("k6","k6","Performance","Bounded smoke/load profiles, latency and error thresholds; requires explicit load-test opt-in.",List.of("load.js")));
    @GetMapping public List<Map<String,Object>> list() {
        requireRead();
        return TEMPLATES.stream().map(t->Map.<String,Object>of("id",t.id,"name",t.name,"category",t.category,"description",t.description,"version",1,"execution","DOWNLOAD_ONLY")).toList();
    }
    @GetMapping("/{id}/download") public ResponseEntity<byte[]> download(@PathVariable String id) throws IOException {
        requireRead();
        var template=TEMPLATES.stream().filter(t->t.id.equals(id)).findFirst().orElseThrow(()->ApiException.bad("Choose a registered test project"));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip"))
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename("forge-tests-"+template.id+"-v1.zip").build().toString())
            .header(HttpHeaders.CACHE_CONTROL,"no-store").header("X-Content-Type-Options","nosniff").body(archive(template));
    }
    private static byte[] archive(Template template) throws IOException {
        try(var buffer=new ByteArrayOutputStream();var zip=new ZipOutputStream(buffer)) {
            append(zip,"README.md","/test-projects/README.md");
            append(zip,".gitignore","/test-projects/project.gitignore");
            for(String file:template.files) append(zip,file,"/test-projects/"+template.id+"/"+file);
            zip.finish();return buffer.toByteArray();
        }
    }
    private static void append(ZipOutputStream zip,String name,String resource) throws IOException {
        try(var input=FlowTestProjectController.class.getResourceAsStream(resource)) {
            if(input==null) throw new IOException("Registered test-project resource unavailable");
            ZipEntry entry=new ZipEntry(name); entry.setTime(0); zip.putNextEntry(entry);input.transferTo(zip);zip.closeEntry();
        }
    }
    private static void requireRead() {
        if(!AccessContext.current().map(p->p.hasPermission("datascope.read")).orElse(false)) throw ApiException.forbidden("Data scope read permission required");
    }
}
