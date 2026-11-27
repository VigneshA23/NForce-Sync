package com.nforceone.sync.statusreport;

import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.statusreport.dto.PocCandidateDto;
import jakarta.persistence.Entity;
import org.hibernate.SessionFactory;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The two JPQL queries behind the Status Report POC (the "allocated on today" check and the candidate search) must parse
 * and validate against the real entity model. The controller tests mock the repositories, so without this a typo in a query
 * string would only show up when the backend starts. Builds Hibernate's metadata from the real {@code @Entity} classes and
 * asks it to compile the exact {@code @Query} strings — no database is contacted (JDBC metadata access is switched off).
 *
 * NOT covered here, and not coverable without a database: the two native UPDATE statements in ProjectRepository and how
 * PostgreSQL treats {@code LIKE ... ESCAPE '!'}. Those need the database-backed IT.
 */
class PocQueriesParseTest {

    private static SessionFactory sessionFactory;

    @BeforeAll
    static void buildSessionFactory() {
        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", "false")
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .build();
        MetadataSources sources = new MetadataSources(registry);
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
        scanner.findCandidateComponents("com.nforceone.sync").forEach(def -> {
            try {
                sources.addAnnotatedClass(Class.forName(def.getBeanClassName()));
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        });
        Metadata metadata = sources.buildMetadata();
        sessionFactory = metadata.buildSessionFactory();
    }

    @AfterAll
    static void close() {
        if (sessionFactory != null) sessionFactory.close();
    }

    private static String queryOf(String methodName) {
        for (Method m : AllocationRepository.class.getDeclaredMethods()) {
            if (m.getName().equals(methodName)) {
                Query q = m.getAnnotation(Query.class);
                assertNotNull(q, methodName + " must carry an @Query");
                return q.value();
            }
        }
        throw new AssertionError("no such repository method: " + methodName);
    }

    @Test
    void theAllocatedOnQueryCompilesAgainstTheEntityModel() {
        String jpql = queryOf("isAllocatedOn");
        assertDoesNotThrow(() -> {
            try (var session = sessionFactory.openSession()) {
                session.createQuery(jpql, Boolean.class)
                        .setParameter("projectId", 1L)
                        .setParameter("employeeId", 2L)
                        .setParameter("today", LocalDate.of(2026, 11, 25));
            }
        });
    }

    @Test
    void theCandidateQueryCompilesAndReturnsTheIdNameDto() {
        String jpql = queryOf("findPocCandidates");
        assertDoesNotThrow(() -> {
            try (var session = sessionFactory.openSession()) {
                session.createQuery(jpql, PocCandidateDto.class)
                        .setParameter("projectId", 1L)
                        .setParameter("today", LocalDate.of(2026, 11, 25))
                        .setParameter("pattern", "%ann%");
            }
        });
    }
}
