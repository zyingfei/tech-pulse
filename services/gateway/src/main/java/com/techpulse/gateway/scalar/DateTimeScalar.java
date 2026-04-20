package com.techpulse.gateway.scalar;

import com.netflix.graphql.dgs.DgsScalar;
import graphql.language.StringValue;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.CoercingSerializeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/** DateTime scalar: serializes as ISO-8601 string, accepts String inputs. */
@DgsScalar(name = "DateTime")
public class DateTimeScalar implements Coercing<Instant, String> {

    @Override
    public String serialize(Object dataFetcherResult) throws CoercingSerializeException {
        if (dataFetcherResult instanceof Instant instant) {
            return instant.toString();
        }
        if (dataFetcherResult instanceof OffsetDateTime odt) {
            return odt.toInstant().toString();
        }
        if (dataFetcherResult instanceof String s) {
            return s;
        }
        throw new CoercingSerializeException(
                "Expected Instant, OffsetDateTime, or String, got: " + dataFetcherResult);
    }

    @Override
    public Instant parseValue(Object input) throws CoercingParseValueException {
        try {
            return Instant.parse(input.toString());
        } catch (DateTimeParseException e) {
            throw new CoercingParseValueException("Invalid DateTime: " + input, e);
        }
    }

    @Override
    public Instant parseLiteral(Object input) throws CoercingParseLiteralException {
        if (input instanceof StringValue sv) {
            try {
                return Instant.parse(sv.getValue());
            } catch (DateTimeParseException e) {
                throw new CoercingParseLiteralException(
                        "Invalid DateTime literal: " + sv.getValue(), e);
            }
        }
        throw new CoercingParseLiteralException("Expected StringValue, got: " + input);
    }
}
