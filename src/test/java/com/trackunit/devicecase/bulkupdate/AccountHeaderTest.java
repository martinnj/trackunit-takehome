package com.trackunit.devicecase.bulkupdate;

import static org.assertj.core.api.Assertions.assertThat;

import com.trackunit.devicecase.TestDatabase;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;

/** Runs over real HTTP, because the header and the GraphiQL page only exist there. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestDatabase.class)
class AccountHeaderTest {

    private static final String BULK_UPDATE = "{ bulkUpdate(id: 1) { id } }";
    private static final String INTROSPECTION = "{ __schema { queryType { name } } }";

    @Autowired
    private TestRestTemplate http;

    @Test
    void anOperationWithTheHeaderIsAccepted() {
        assertThat(post(BULK_UPDATE, "acc_nordbyg")).doesNotContain("errors");
    }

    @Test
    void anOperationWithoutTheHeaderGetsAClearError() {
        assertThat(post(BULK_UPDATE, null)).contains("The X-Account-Id header is required", "BAD_REQUEST");
    }

    @Test
    void aBlankHeaderCountsAsMissing() {
        assertThat(post(BULK_UPDATE, " ")).contains("The X-Account-Id header is required", "BAD_REQUEST");
    }

    /** GraphiQL fetches the schema without the header when it opens. */
    @Test
    void graphiQlLoadsWithoutTheHeader() {
        assertThat(http.getForEntity("/graphiql", String.class).getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(post(INTROSPECTION, null)).contains("Query").doesNotContain("errors");
    }

    private String post(String query, String accountId) {
        HttpHeaders headers = new HttpHeaders();
        if (accountId != null) {
            headers.set("X-Account-Id", accountId);
        }
        return http.postForObject("/graphql", new HttpEntity<>(Map.of("query", query), headers), String.class);
    }
}
