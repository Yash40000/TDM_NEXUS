import org.junit.*;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.openqa.selenium.*;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.support.ui.*;
import java.nio.file.*;
import java.net.URI;
import java.time.Duration;
import java.util.*;

@RunWith(Parameterized.class)
public class ForgeBrowserTest {
    private final String name,path,selector;
    public ForgeBrowserTest(String name,String path,String selector){this.name=name;this.path=path;this.selector=selector;}
    @Parameterized.Parameters(name="{0}") public static Collection<Object[]> cases() throws Exception {
        Properties p=new Properties();try(var in=Files.newInputStream(Path.of("cases.properties"))){p.load(in);}
        List<Object[]> result=new ArrayList<>();for(String id:p.getProperty("cases","").split(",")){id=id.trim();if(!id.isEmpty())result.add(new Object[]{id,p.getProperty(id+".path"),p.getProperty(id+".selector")});}
        if(result.isEmpty())throw new IllegalArgumentException("Define at least one test case");return result;
    }
    @Test public void visibleContent() throws Exception {
        String base=Objects.requireNonNull(System.getenv("FORGE_TEST_BASE_URL"),"Set FORGE_TEST_BASE_URL");
        URI uri=URI.create(base);if(!Set.of("http","https").contains(uri.getScheme())||uri.getUserInfo()!=null)throw new IllegalArgumentException("Use an HTTP(S) target without credentials");
        if(path==null||!path.startsWith("/")||path.startsWith("//")||path.contains("\\"))throw new IllegalArgumentException("Use an origin-relative case path");
        var driver=new RemoteWebDriver(URI.create(Objects.requireNonNull(System.getenv("SELENIUM_REMOTE_URL"),"Set SELENIUM_REMOTE_URL")).toURL(),new ChromeOptions().addArguments("--headless=new"));
        try{driver.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(30));driver.get(uri.resolve(path).toString());new WebDriverWait(driver,Duration.ofSeconds(15)).until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector(selector)));}
        finally{driver.quit();}
    }
}
