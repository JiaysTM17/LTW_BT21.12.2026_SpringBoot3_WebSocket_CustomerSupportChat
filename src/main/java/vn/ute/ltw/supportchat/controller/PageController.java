package vn.ute.ltw.supportchat.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class PageController {

    @GetMapping("/")
    public String customerPage() {
        return "customer";
    }

    @GetMapping("/agent")
    public String agentPage() {
        return "agent";
    }
}
