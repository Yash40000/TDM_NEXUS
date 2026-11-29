package io.forgetdm.demo.bank;

import org.springframework.stereotype.Controller;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;

@Controller class Pages {
    @Value("${lab.mode}") String mode;
    @GetMapping("/") String index(){return "forward:/"+(mode.equals("bank")?"bank.html":"studio.html");}
}
