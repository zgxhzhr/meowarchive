package io.github.zgxhzhr.meowarchive.exporter.recipe;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeProvidersTest {

    /** 一个只有可用性开关的假枚举端，用来验证"入口是否显示"的判断。 */
    private record FakeProvider(String id, boolean available) implements RecipeProvider {
        @Override
        public String version() {
            return "test";
        }

        @Override
        public boolean isAvailable() {
            return available;
        }

        @Override
        public void collect(RecipeFilter filter, RecipeCollector collector) {
            // 测试用，不产出
        }
    }

    @Test
    void hidesEntryWhenNoProviderIsAvailable() {
        RecipeProviders providers = new RecipeProviders();
        providers.register(new FakeProvider("jei", false));
        providers.register(new FakeProvider("rei", false));

        assertFalse(providers.available());
        assertTrue(providers.active().isEmpty());
        assertEquals(0, providers.usable().size());
    }

    @Test
    void prefersJeiWhenBothAreAvailable() {
        RecipeProviders providers = new RecipeProviders();
        providers.register(new FakeProvider("rei", true));
        providers.register(new FakeProvider("jei", true));

        assertTrue(providers.available());
        assertEquals("jei", providers.active().orElseThrow().id());
    }

    @Test
    void fallsBackToReiWhenJeiIsMissing() {
        RecipeProviders providers = new RecipeProviders();
        providers.register(new FakeProvider("rei", true));

        assertEquals("rei", providers.active().orElseThrow().id());
    }

    @Test
    void ignoresUnavailableProviderEvenWhenRegisteredFirst() {
        RecipeProviders providers = new RecipeProviders();
        providers.register(new FakeProvider("jei", false));
        providers.register(new FakeProvider("rei", true));

        List<String> usable = providers.usable().stream().map(RecipeProvider::id).toList();
        assertEquals(List.of("rei"), usable);
        assertEquals("rei", providers.active().orElseThrow().id());
    }
}
