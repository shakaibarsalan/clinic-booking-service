package dev.shakaib.booking;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Each clinic has its own key, which opens only that clinic. */
@Configuration
class ClinicKeys implements WebMvcConfigurer, HandlerInterceptor {

    private final BookingProperties properties;

    ClinicKeys(BookingProperties properties) {
        this.properties = properties;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/clinics/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        String name = variables instanceof Map<?, ?> map && map.get("clinic") instanceof String s ? s : "";
        BookingProperties.Clinic clinic = properties.clinics().get(name);
        String key = request.getHeader("X-Api-Key");
        // The same answer for a wrong key and an unknown clinic, so nobody can find out which clinics exist.
        if (clinic == null || key == null
                || !MessageDigest.isEqual(sha256(key), HexFormat.of().parseHex(clinic.keySha256()))) {
            throw new BookingException(HttpStatus.UNAUTHORIZED, "wrong or missing X-Api-Key", "I can't reach the calendar right now.");
        }
        return true;
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
