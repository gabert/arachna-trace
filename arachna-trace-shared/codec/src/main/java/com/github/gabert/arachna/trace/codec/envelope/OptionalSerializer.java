package com.github.gabert.arachna.trace.codec.envelope;

import java.io.IOException;
import java.util.Optional;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;

/** Writes the content of an Optional as {@code {"value": ...}}, an empty one as {@code {}}. */
final class OptionalSerializer extends StdSerializer<Optional<?>> {
   OptionalSerializer() {
      super(Optional.class, false);
   }

   @Override
   public void serialize(Optional<?> value, JsonGenerator gen, SerializerProvider provider) throws IOException {
      gen.writeStartObject();
      if (value.isPresent()) provider.defaultSerializeField("value", value.get(), gen);
      gen.writeEndObject();
   }
}
