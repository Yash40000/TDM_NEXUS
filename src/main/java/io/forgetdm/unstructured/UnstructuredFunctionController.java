package io.forgetdm.unstructured;

import io.forgetdm.core.mask.MaskFunction;
import io.forgetdm.policy.MaskingScriptService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** File rules receive one matched value, not a database row. Never advertise row-dependent functions. */
@RestController
@RequestMapping("/api/unstructured")
public class UnstructuredFunctionController {
    private static final Set<MaskFunction> ROW_DEPENDENT = Set.of(
            MaskFunction.BY_INDICATOR, MaskFunction.PHONE_SPLIT, MaskFunction.SSN_SPLIT, MaskFunction.DATE_SPLIT,
            MaskFunction.DERIVED);
    private final MaskingScriptService scripts;
    public UnstructuredFunctionController(MaskingScriptService scripts) { this.scripts = scripts; }
    public record ScriptOption(String name, String description) {}
    public record FunctionCatalog(List<String> functions, List<ScriptOption> scripts) {}

    @GetMapping("/functions")
    public FunctionCatalog functions() {
        return new FunctionCatalog(
                Arrays.stream(MaskFunction.values()).filter(fn -> !ROW_DEPENDENT.contains(fn)).map(Enum::name).toList(),
                scripts.list().stream().filter(script -> "GLOBAL".equalsIgnoreCase(script.getVisibility()))
                        .map(script -> new ScriptOption(script.getName(), script.getDescription())).toList());
    }
}
