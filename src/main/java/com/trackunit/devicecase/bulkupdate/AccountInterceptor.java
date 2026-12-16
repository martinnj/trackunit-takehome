package com.trackunit.devicecase.bulkupdate;

import graphql.GraphQLContext;
import org.springframework.graphql.server.WebGraphQlInterceptor;
import org.springframework.graphql.server.WebGraphQlRequest;
import org.springframework.graphql.server.WebGraphQlResponse;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Passes the X-Account-Id header on to the controller, through the GraphQL context of the request.
 *
 * <p>A request without the header is let through, because GraphiQL sends one to load the schema.
 * Operations that need the account call {@link #requireAccountId}, which fails if it is missing.
 */
@Component
class AccountInterceptor implements WebGraphQlInterceptor {

    private static final String HEADER = "X-Account-Id";
    private static final String CONTEXT_KEY = "accountId";

    @Override
    public Mono<WebGraphQlResponse> intercept(WebGraphQlRequest request, Chain chain) {
        String accountId = request.getHeaders().getFirst(HEADER);
        if (accountId != null && !accountId.isBlank()) {
            request.configureExecutionInput((input, builder) ->
                    builder.graphQLContext(context -> context.put(CONTEXT_KEY, accountId.trim())).build());
        }
        return chain.next(request);
    }

    static String requireAccountId(GraphQLContext context) {
        String accountId = context.get(CONTEXT_KEY);
        if (accountId == null) {
            throw new MissingAccountException("The " + HEADER + " header is required");
        }
        return accountId;
    }
}
