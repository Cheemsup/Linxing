package org.linxing.linxing_agent.common.controller;

import org.linxing.linxing_agent.common.result.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 容器健康探针入口（免 JWT，见 WebMvcConfig 排除列表）。
 * 仅表示进程已能正常处理 HTTP 请求，不校验下游依赖（PG/Redis/Python）是否可用，
 * 避免下游抖动导致容器被反复重启。
 */
@RestController
public class HealthController {

    @GetMapping("/health")
    public Result<String> health() {
        return Result.success("ok");
    }
}
