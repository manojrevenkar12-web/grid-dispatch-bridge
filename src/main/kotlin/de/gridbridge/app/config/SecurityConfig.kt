package de.gridbridge.app.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.crypto.factory.PasswordEncoderFactories
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.provisioning.InMemoryUserDetailsManager
import org.springframework.security.web.SecurityFilterChain

/**
 * Three roles. VIEWER reads; TRADER submits delivery schedules; DISPATCHER may send a manual
 * set-point (still through the interlocks) and clear a frozen-acquisition suspicion. No role can
 * switch the interlocks off at runtime. Users come from configuration here; in production this
 * would be the company identity provider (OIDC), which only changes this class.
 */
@Configuration
class SecurityConfig {
    @Bean
    fun passwordEncoder(): PasswordEncoder = PasswordEncoderFactories.createDelegatingPasswordEncoder()

    @Bean
    fun users(props: GridBridgeProperties, encoder: PasswordEncoder): UserDetailsService =
        InMemoryUserDetailsManager(
            props.users.map { u -> User.withUsername(u.name).password(encoder.encode(u.password)).roles(*u.roles.toTypedArray()).build() },
        )

    @Bean
    fun filterChain(http: HttpSecurity): SecurityFilterChain {
        http
            .authorizeHttpRequests {
                it.requestMatchers("/actuator/health/**", "/actuator/prometheus").permitAll()
                it.requestMatchers(HttpMethod.POST, "/api/schedules").hasRole("TRADER")
                it.requestMatchers(HttpMethod.POST, "/api/plants/*/setpoint", "/api/plants/*/clear-frozen").hasRole("DISPATCHER")
                it.requestMatchers(HttpMethod.GET, "/api/**").hasAnyRole("VIEWER", "TRADER", "DISPATCHER")
                it.anyRequest().denyAll()
            }
            .httpBasic {}
            .csrf { it.disable() } // stateless API with basic auth, no browser session
        return http.build()
    }
}
