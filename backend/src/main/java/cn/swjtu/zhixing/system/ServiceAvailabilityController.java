package cn.swjtu.zhixing.system;

import cn.swjtu.zhixing.assistant.AssistantProperties;
import cn.swjtu.zhixing.transit.AmapProperties;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ServiceAvailabilityController {
    private final AmapProperties amap;
    private final AssistantProperties assistant;
    private final boolean demo;

    ServiceAvailabilityController(AmapProperties amap, AssistantProperties assistant, Environment environment) {
        this.amap = amap;
        this.assistant = assistant;
        this.demo = environment.acceptsProfiles(Profiles.of("demo"));
    }

    record Availability(boolean routingConfigured, boolean modelConfigured, boolean demo) {}

    @GetMapping("/api/service-availability")
    ResponseEntity<Availability> availability() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Availability(!demo && !amap.getWebServiceKey().isBlank(), !demo && assistant.isConfigured(), demo));
    }
}
