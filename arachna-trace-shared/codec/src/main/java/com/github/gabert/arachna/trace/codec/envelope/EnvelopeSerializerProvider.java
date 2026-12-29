package com.github.gabert.arachna.trace.codec.envelope;

import java.io.IOException;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.cfg.CacheProvider;
import com.fasterxml.jackson.databind.ser.DefaultSerializerProvider;
import com.fasterxml.jackson.databind.ser.SerializerFactory;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;

/** Gives objects without any property (stateless services) an empty envelope instead of an exception. */
public final class EnvelopeSerializerProvider extends DefaultSerializerProvider {
   public EnvelopeSerializerProvider() {
   }

   private EnvelopeSerializerProvider(SerializerProvider src, SerializationConfig config, SerializerFactory factory) {
      super(src, config, factory);
   }

   private EnvelopeSerializerProvider(EnvelopeSerializerProvider src, CacheProvider caches) {
      super(src, caches);
   }

   @Override
   public DefaultSerializerProvider withCaches(CacheProvider caches) {
      return new EnvelopeSerializerProvider(this, caches);
   }

   @Override
   public DefaultSerializerProvider createInstance(SerializationConfig config, SerializerFactory factory) {
      return new EnvelopeSerializerProvider(this, config, factory);
   }

   @Override
   public JsonSerializer<Object> getUnknownTypeSerializer(Class<?> type) {
      if (type == Object.class) return super.getUnknownTypeSerializer(type);
      return new EnvelopeSerializer(new NoProperties(type));
   }

   private static final class NoProperties extends StdSerializer<Object> {
      NoProperties(Class<?> type) {
         super(type, false);
      }

      @Override
      public void serialize(Object value, JsonGenerator gen, SerializerProvider provider) throws IOException {
         gen.writeStartObject();
         gen.writeEndObject();
      }
   }
}
