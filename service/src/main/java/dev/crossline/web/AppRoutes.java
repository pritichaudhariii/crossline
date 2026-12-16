package dev.crossline.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** The Angular router owns these paths, so a reload has to return the app and not a 404. */
@Controller
class AppRoutes {
    @GetMapping({"/login", "/register"})
    String app() {
        return "forward:/index.html";
    }
}
