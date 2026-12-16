package com.trackunit.devicecase.bulkupdate;

import graphql.GraphQLContext;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.schema.DataFetchingEnvironment;
import java.util.List;
import java.util.Optional;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.GraphQlExceptionHandler;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.stereotype.Controller;

/** Maps GraphQL operations to the service. */
@Controller
class BulkUpdateController {

    private final BulkUpdateService service;

    BulkUpdateController(BulkUpdateService service) {
        this.service = service;
    }

    @QueryMapping
    Optional<BulkUpdate> bulkUpdate(@Argument long id, GraphQLContext context) {
        return service.find(AccountInterceptor.requireAccountId(context), id);
    }

    /** Fills in {@code BulkUpdate.devices}. Spring only calls this when the request asks for that field. */
    @SchemaMapping
    List<BulkUpdateDevice> devices(BulkUpdate bulkUpdate, GraphQLContext context) {
        return service.findDevices(AccountInterceptor.requireAccountId(context), bulkUpdate.id());
    }

    /** Fills in {@code BulkUpdate.reverts}: the original of a revert. Empty for an update. */
    @SchemaMapping
    Optional<BulkUpdate> reverts(BulkUpdate bulkUpdate, GraphQLContext context) {
        if (bulkUpdate.revertsId() == null) {
            return Optional.empty();
        }
        return service.find(AccountInterceptor.requireAccountId(context), bulkUpdate.revertsId());
    }

    /** Fills in {@code BulkUpdate.revertedBy}. */
    @SchemaMapping
    List<BulkUpdate> revertedBy(BulkUpdate bulkUpdate, GraphQLContext context) {
        return service.findRevertsOf(AccountInterceptor.requireAccountId(context), bulkUpdate.id());
    }

    @MutationMapping
    CreateBulkUpdatePayload createBulkUpdate(@Argument CreateBulkUpdateInput input, GraphQLContext context) {
        return service.create(AccountInterceptor.requireAccountId(context), input);
    }

    @MutationMapping
    RevertBulkUpdatePayload revertBulkUpdate(@Argument long id, GraphQLContext context) {
        return service.revert(AccountInterceptor.requireAccountId(context), id);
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
