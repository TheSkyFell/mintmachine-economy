package com.mintmachine.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

class RecipeJsonTest {
    private static final Set<String> ITEMS = Set.of("a:gold_sheet", "a:cog", "a:big_cog", "a:nugget", "a:incomplete",
            "a:mechanism", "a:junk", "a:bottle", "a:juice", "a:mold", "a:ingot", "a:bowl", "a:ore", "a:crushed",
            "a:stick", "a:tooth", "a:trident", "a:press", "a:print", "a:silicon", "witchery:jar", "a:heart",
            "a:soup", "a:brew");
    private static final Set<String> FLUIDS = Set.of("a:juice_fluid", "a:molten", "a:flowing_molten");

    private static final RecipeJson.Lookup L = new RecipeJson.Lookup() {
        public boolean isItem(String id) {
            return ITEMS.contains(id);
        }

        public boolean isFluid(String id) {
            return FLUIDS.contains(id);
        }

        public List<String> itemTag(String tag) {
            return Map.of("c:plates/gold", List.of("a:gold_sheet"), "c:nuggets/x", List.of("a:nugget"))
                    .getOrDefault(tag, List.of());
        }

        public List<String> fluidTag(String tag) {
            return tag.equals("c:molten") ? List.of("a:molten", "a:flowing_molten") : List.of();
        }
    };

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @Test
    void outputsWithChancesAndFluids() {
        JsonObject j = json("{\"results\":[{\"id\":\"a:crushed\",\"count\":7},{\"id\":\"a:crushed\",\"chance\":0.25},"
                + "{\"id\":\"a:junk\",\"chance\":0.5},{\"id\":\"a:molten\",\"amount\":90}]}");
        List<RecipeJson.Out> outs = RecipeJson.outputs(j, L);
        assertEquals(4, outs.size());
        assertEquals(7.0, outs.get(0).amount(), 1e-9);
        assertEquals(0.25, outs.get(1).amount(), 1e-9);
        assertTrue(outs.get(3).fluid());
        assertEquals(90.0, outs.get(3).amount(), 1e-9);
    }

    @Test
    void wrappedAndBlockStateOutputs() {
        assertEquals("a:ingot", RecipeJson.outputs(json("{\"result\":{\"item\":{\"id\":\"a:ingot\",\"count\":1}}}"), L)
                .get(0).id());
        assertEquals("a:ore", RecipeJson.outputs(json("{\"output\":\"a:ore\"}"), L).get(0).id());
        assertEquals("a:ore", RecipeJson.outputs(json("{\"output\":{\"name\":\"a:ore\"}}"), L).get(0).id());
    }

    @Test
    void sequencedAssemblyCountsEachLoopAndSkipsTheWorkpieceAndKeptTools() {
        JsonObject j = json(
                "{\"type\":\"create:sequenced_assembly\",\"ingredient\":{\"tag\":\"c:plates/gold\"},"
                    + "\"loops\":5,\"transitional_item\":{\"id\":\"a:incomplete\"},\"sequence\":["
                    + "{\"type\":\"create:deploying\",\"ingredients\":[[{\"item\":\"a:incomplete\"},{\"tag\":\"c:plates/gold\"}],{\"item\":\"a:cog\"}]},"
                    + "{\"type\":\"create:deploying\",\"ingredients\":[{\"item\":\"a:incomplete\"},{\"item\":\"a:press\"}],\"keep_held_item\":true},"
                    + "{\"type\":\"create:filling\",\"ingredients\":[{\"item\":\"a:incomplete\"},{\"type\":\"neoforge:single\",\"fluid\":\"a:molten\",\"amount\":10}]}],"
                    + "\"results\":[{\"id\":\"a:mechanism\",\"chance\":120},{\"id\":\"a:junk\",\"chance\":8},{\"id\":\"a:nugget\",\"chance\":8},{\"id\":\"a:cog\",\"chance\":4}]}");
        RecipeJson.Inputs in = RecipeJson.sequenced(j, L);
        assertEquals(1 + 5, in.slots().size()); // the gold sheet, then a cog each loop; the press is kept
        assertEquals(List.of("a:gold_sheet"), in.slots().get(0));
        assertEquals(1, in.fluids().size());
        assertEquals(50.0, in.fluids().get(0).amount(), 1e-9);
        assertEquals(120.0 / 140.0, RecipeJson.sequencedYield(j, L), 1e-9);
    }

    @Test
    void shapedPatternCountsEachKey() {
        JsonObject j = json(
                "{\"type\":\"minecraft:crafting_shaped\",\"key\":{\"#\":{\"item\":\"a:stick\"},\"X\":{\"item\":\"a:tooth\"}},\"pattern\":[\""
                    + " XX\",\" #X\",\"#  \"],\"result\":{\"id\":\"a:trident\"}}");
        RecipeJson.Inputs in = RecipeJson.inputs(j, L);
        assertEquals(5, in.slots().size());
        assertEquals(3, in.slots().stream().filter(s -> s.contains("a:tooth")).count());
    }

    @Test
    void fluidsSizedIngredientsAndTagsWithoutFlowingFluids() {
        JsonObject j = json(
                "{\"ingredients\":[{\"item\":\"a:bottle\"},{\"type\":\"neoforge:tag\",\"tag\":\"c:molten\",\"amount\":250},"
                    + "{\"ingredient\":{\"item\":\"a:nugget\"},\"count\":3}],\"results\":[{\"id\":\"a:juice\"}]}");
        RecipeJson.Inputs in = RecipeJson.inputs(j, L);
        assertEquals(4, in.slots().size()); // the bottle and 3 nuggets
        assertEquals(List.of("a:molten"), in.fluids().get(0).ids());
        assertEquals(250.0, in.fluids().get(0).amount(), 1e-9);
    }

    @Test
    void manaAndAspectsCost() {
        JsonObject j =
                json("{\"mana\":10000,\"aspects\":[{\"aspect\":\"x\",\"amount\":4},{\"aspect\":\"y\",\"amount\":6}]}");
        assertEquals(10000 * 0.0002 + 10 * 0.05, RecipeJson.extraCost(j, 0.0002, 0.05, 0.001), 1e-9);
    }

    @Test
    void componentsFindsCyclesAndChains() {
        Map<String, Set<String>> edges = Map.of("ingot", Set.of("block"), "block", Set.of("ingot", "stairs"),
                "ore", Set.of("ingot"));
        List<List<String>> comps = PriceGraph.components(List.of("ore", "ingot", "block", "stairs"), edges);
        assertEquals(3, comps.size());
        assertTrue(comps.stream().anyMatch(c -> c.size() == 2 && c.contains("ingot") && c.contains("block")));
    }

    @Test
    void witcheryItemStackInputsAndAltarPower() {
        JsonObject j = json("{\"type\":\"witchery:cauldron_crafting\",\"altarPower\":500,\"inputItems\":["
                + "{\"itemStack\":{\"id\":\"a:soup\",\"count\":2},\"color\":-1,\"order\":0},"
                + "{\"itemStack\":{\"id\":\"a:heart\",\"count\":1},\"color\":-1,\"order\":1}],"
                + "\"outputItems\":[{\"id\":\"a:brew\",\"count\":1}]}");
        assertEquals(3, RecipeJson.inputs(j, L).slots().size());
        assertEquals("a:brew", RecipeJson.outputs(j, L).get(0).id());
        assertEquals(0.5, RecipeJson.extraCost(j, 0, 0, 0.001), 1e-9);
    }

    @Test
    void itemStackFormIsOnlyReadForWitchery() {
        JsonObject j = json("{\"type\":\"a:pot\",\"ingredients\":[{\"item\":\"a:stick\"}],"
                + "\"container\":{\"id\":\"a:bowl\",\"count\":1}}");
        assertEquals(1, RecipeJson.inputs(j, L).slots().size());
    }

    @Test
    void distilleryFillsJars() {
        JsonObject j = json("{\"type\":\"witchery:distilling\",\"altar_power\":5,\"jar_consumption\":3,"
                + "\"inputs\":[{\"item\":\"a:ore\"}],\"outputs\":[{\"id\":\"a:crushed\",\"count\":2},"
                + "{\"id\":\"a:junk\",\"count\":1}]}");
        List<List<String>> slots = RecipeJson.inputs(j, L).slots();
        assertEquals(4, slots.size());
        assertEquals(List.of("witchery:jar"), slots.get(3));
        assertEquals(2, RecipeJson.outputs(j, L).size());
    }

    @Test
    void ritualOfferingsAndSummonedItems() {
        JsonObject j = json("{\"type\":\"witchery:ritual\",\"altar_power\":3000,\"ritual_events\":["
                + "{\"type\":\"witchery:consume_items\",\"items\":[{\"item\":{\"item\":\"a:heart\"}},"
                + "{\"item\":{\"tag\":\"c:nuggets/x\"}}]},"
                + "{\"type\":\"witchery:run_command\",\"command\":\"say hi\"},"
                + "{\"type\":\"witchery:summon_item\",\"items\":[{\"id\":\"a:brew\",\"count\":2}]}]}");
        RecipeJson.Inputs in = RecipeJson.ritualInputs(j, L);
        assertEquals(2, in.slots().size());
        assertEquals(List.of("a:nugget"), in.slots().get(1));
        List<RecipeJson.Out> outs = RecipeJson.ritualOutputs(j, L);
        assertEquals("a:brew", outs.get(0).id());
        assertEquals(2.0, outs.get(0).amount(), 1e-9);
        assertTrue(RecipeJson.inputs(j, L).slots().isEmpty());
    }
}
