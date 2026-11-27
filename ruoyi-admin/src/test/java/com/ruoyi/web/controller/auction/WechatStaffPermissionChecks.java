package com.ruoyi.web.controller.auction;

import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.framework.web.service.PermissionService;
import java.util.Set;
import org.springframework.context.annotation.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableGlobalMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;

public class WechatStaffPermissionChecks {
    @Configuration
    @EnableGlobalMethodSecurity(prePostEnabled=true,proxyTargetClass=true)
    static class Rules {
        @Bean("ss") PermissionService permission() { return new PermissionService(); }
        @Bean WechatStaffAdminController controller() { return new WechatStaffAdminController(null); }
    }
    public static void main(String[] args) {
        try (AnnotationConfigApplicationContext context=new AnnotationConfigApplicationContext(Rules.class)) {
            Class<?> attributes=org.springframework.web.context.request.RequestAttributes.class;
            org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                    (org.springframework.web.context.request.RequestAttributes)java.lang.reflect.Proxy.newProxyInstance(
                            attributes.getClassLoader(),new Class<?>[]{attributes},(proxy,method,arguments)->null));
            LoginUser user=new LoginUser();
            user.setPermissions(Set.of("auction:manage"));
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,Set.of()));
            try {
                context.getBean(WechatStaffAdminController.class).issue("officialOrderRecipient");
                throw new AssertionError("Unauthorized ticket created");
            } catch (AccessDeniedException expected) {
                System.out.println("PASS Spring method security denied ticket creation without auction:live:manage");
            }
        } finally { SecurityContextHolder.clearContext(); org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes(); }
    }
}
