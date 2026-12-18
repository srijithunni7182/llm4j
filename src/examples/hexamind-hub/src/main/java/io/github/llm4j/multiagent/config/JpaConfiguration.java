package io.github.llm4j.multiagent.config;

import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * Repositories and entities live in more than one package. This sits apart from the application
 * class so that web slice tests, which load no database, do not try to build the repositories.
 */
@Configuration
@EnableJpaRepositories(basePackages = "io.github.llm4j")
@EntityScan(basePackages = "io.github.llm4j")
public class JpaConfiguration {}
