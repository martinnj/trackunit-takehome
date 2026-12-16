package com.trackunit.devicecase.bulkupdate;

import graphql.GraphQLContext;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.schema.DataFetchingEnvironment;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.GraphQlExceptionHandler;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.stereotype.Controller;

/** Maps GraphQL operations to the service. */
@Controller
class BulkUpdateController {

    private final BulkUpdateService service;

    BulkUpdateController(BulkUpdateService service) {
        this.service = service;
    }

    /** Only checks the account for now. Task 3.1 looks up the bulk update. */
    @QueryMapping
    Object bulkUpdate(GraphQLContext context) {
        AccountInterceptor.requireAccountId(context);
        return null;
    }

    @MutationMapping
    CreateBulkUpdatePayload createBulkUpdate(@Argument CreateBulkUpdateInput input, GraphQLContext context) {
        return service.create(AccountInterceptor.requireAccountId(context), input);
    }

    /** Without this, Spring hides the message behind a generic INTERNAL_ERROR. */
    @GraphQlExceptionHandler
    GraphQLError handleMissingAccount(MissingAccountException e, DataFetchingEnvironment environment) {
        return GraphqlErrorBuilder.newError(environment)
                .errorType(ErrorType.BAD_REQUEST)
                .message(e.getMessage())
                .build();
    }
}
