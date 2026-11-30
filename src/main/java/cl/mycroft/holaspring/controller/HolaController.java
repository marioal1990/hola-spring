package cl.mycroft.holaspring.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetAddress;
import java.net.UnknownHostException;

@RestController
public class HolaController {

    @Value("${APP_VERSION:v1}")
    private String version;

    @GetMapping("/hello")
    public String hello() throws UnknownHostException {
        return "Hola desde " + InetAddress.getLocalHost().getHostName()
                + " (" + version + ")\n";
    }
}
