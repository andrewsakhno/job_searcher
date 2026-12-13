package com.jobsearcher;

import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.TestPropertySource;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * {@link DataJpaTest} against the embedded H2 database, with the Hibernate settings the production
 * (PostgreSQL-oriented) entity model needs to run there:
 * <ul>
 *   <li>{@code H2Dialect} — {@code application.properties} pins {@code PostgreSQLDialect}, whose
 *       {@code insert ... returning} syntax H2 rejects;</li>
 *   <li>globally quoted identifiers — some column names (e.g. {@code value}) are reserved in H2;</li>
 *   <li>…but not quoting {@code columnDefinition}s — otherwise {@code "TEXT"} is read as an unknown
 *       domain name and the DDL for every table using it silently fails.</li>
 * </ul>
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@DataJpaTest
@TestPropertySource(properties = {
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.globally_quoted_identifiers=true",
        "spring.jpa.properties.hibernate.globally_quoted_identifiers_skip_column_definitions=true"
})
public @interface H2DataJpaTest {
}
