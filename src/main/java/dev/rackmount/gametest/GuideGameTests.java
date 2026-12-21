package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 19 acceptance tests (DESIGN.md §12, §15): the GuideME guide. GuideME renders the pages on
 * the client only, so the server checks what it can without GuideME's classes: every page parses
 * its front matter, links to pages and items that exist, every Rackmount item has a page, and with
 * GuideME loaded the guide book recipe makes GuideME's guide item for {@code rackmount:guide}.
 * The full page compile runs on a client with {@code -Dguideme.validateAtStartup=rackmount:guide}.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class GuideGameTests {

    private static final String ROOT = "assets/rackmount/guides/rackmount/guide";
    /** Item ids in tags: {@code <ItemLink id="ns:path" />}, {@code <RecipesFor id=...>}, images. */
    private static final Pattern TAG_ID = Pattern.compile("<(ItemLink|ItemImage|BlockImage|RecipesFor|RecipeFor)\\s+id=\"([^\"]+)\"");
    private static final Pattern LINK = Pattern.compile("\\]\\(([^)#]+\\.md)\\)");

    private GuideGameTests() {
    }

    /** Page id (path under the guide root) to its text. */
    private static Map<String, String> pages() {
        Path root = ModList.get().getModFileById(Rackmount.MOD_ID).getFile().findResource(ROOT.split("/"));
        Map<String, String> out = new HashMap<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".md")).toList()) {
                out.put(root.relativize(p).toString().replace('\\', '/'), Files.readString(p));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    /** The front matter's lines (between the first two {@code ---}). */
    private static List<String> frontMatter(String text) {
        String[] lines = text.split("\\R");
        List<String> out = new ArrayList<>();
        if (lines.length == 0 || !lines[0].equals("---")) {
            return null;
        }
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].equals("---")) {
                return out;
            }
            out.add(lines[i]);
        }
        return null;
    }

    /** A page path relative to {@code from}'s folder, normalised ({@code ../} resolved). */
    private static String resolve(String from, String target) {
        Path base = Path.of(from).getParent();
        Path p = base == null ? Path.of(target) : base.resolve(target);
        return p.normalize().toString().replace('\\', '/');
    }

    @GameTest(template = "empty", batch = "guide19", timeoutTicks = 100)
    public static void guidePagesLinkToThingsThatExist(GameTestHelper h) {
        Map<String, String> pages = pages();
        h.assertTrue(pages.containsKey("index.md") && pages.size() >= 20, "guide pages: " + pages.keySet());
        Set<ResourceLocation> covered = new HashSet<>();
        List<String> problems = new ArrayList<>();
        Map<String, Set<ResourceLocation>> links = new HashMap<>();
        for (Map.Entry<String, String> page : pages.entrySet()) {
            String id = page.getKey();
            List<String> fm = frontMatter(page.getValue());
            if (fm == null) {
                problems.add(id + ": no front matter");
                continue;
            }
            boolean title = false;
            boolean inItems = false;
            for (String line : fm) {
                String t = line.trim();
                title |= t.startsWith("title: ") && t.length() > 7;
                if (t.startsWith("parent: ") && !pages.containsKey(t.substring(8))) {
                    problems.add(id + ": parent " + t.substring(8) + " is no page");
                }
                if (t.startsWith("icon: ") && !BuiltInRegistries.ITEM.containsKey(ResourceLocation.parse(t.substring(6)))) {
                    problems.add(id + ": icon " + t.substring(6) + " is no item");
                }
                if (!line.startsWith(" ")) {
                    inItems = t.equals("item_ids:");
                } else if (inItems && t.startsWith("- ")) {
                    ResourceLocation item = ResourceLocation.parse(t.substring(2));
                    if (!BuiltInRegistries.ITEM.containsKey(item)) {
                        problems.add(id + ": item_ids has unknown " + item);
                    }
                    covered.add(item);
                }
            }
            if (!title) {
                problems.add(id + ": no navigation title");
            }
            Matcher m = TAG_ID.matcher(page.getValue());
            while (m.find()) {
                ResourceLocation target = ResourceLocation.parse(m.group(2));
                boolean block = m.group(1).equals("BlockImage");
                if (block ? !BuiltInRegistries.BLOCK.containsKey(target) : !BuiltInRegistries.ITEM.containsKey(target)) {
                    problems.add(id + ": " + m.group(1) + " of unknown " + target);
                }
                if (m.group(1).equals("ItemLink")) {
                    links.computeIfAbsent(id, k -> new HashSet<>()).add(target);
                }
            }
            Matcher l = LINK.matcher(page.getValue());
            while (l.find()) {
                if (!pages.containsKey(resolve(id, l.group(1)))) {
                    problems.add(id + ": link to missing page " + l.group(1));
                }
            }
        }
        // An ItemLink needs a page that lists the item in its item_ids.
        links.forEach((id, targets) -> targets.stream().filter(t -> !covered.contains(t))
                .forEach(t -> problems.add(id + ": ItemLink to " + t + ", which no page lists")));
        // Every Rackmount item has a page.
        Set<ResourceLocation> missing = new TreeSet<>();
        for (ResourceLocation item : BuiltInRegistries.ITEM.keySet()) {
            if (item.getNamespace().equals(Rackmount.MOD_ID) && !covered.contains(item)) {
                missing.add(item);
            }
        }
        if (!missing.isEmpty()) {
            problems.add("items without a guide page: " + missing);
        }
        h.assertTrue(problems.isEmpty(), String.join("; ", problems));
        h.succeed();
    }

    /** With GuideME, a book and a cable make GuideME's guide item opening {@code rackmount:guide}; without it, no recipe. */
    @GameTest(template = "empty", batch = "guide19", timeoutTicks = 100)
    public static void guideBookRecipeOnlyWithGuideMe(GameTestHelper h) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "guide");
        var recipe = h.getLevel().getRecipeManager().byKey(id);
        if (!ModList.get().isLoaded("guideme")) {
            h.assertTrue(recipe.isEmpty(), "the guide recipe exists without GuideME");
            h.succeed();
            return;
        }
        h.assertTrue(recipe.isPresent(), "no guide recipe with GuideME");
        RecipeHolder<?> holder = recipe.get();
        ItemStack out = holder.value().getResultItem(h.getLevel().registryAccess());
        h.assertTrue(BuiltInRegistries.ITEM.getKey(out.getItem()).equals(ResourceLocation.fromNamespaceAndPath("guideme", "guide")),
                "the recipe makes " + out);
        DataComponentType<?> guideId = BuiltInRegistries.DATA_COMPONENT_TYPE.get(
                ResourceKey.create(Registries.DATA_COMPONENT_TYPE, ResourceLocation.fromNamespaceAndPath("guideme", "guide_id")));
        h.assertTrue(guideId != null && id.equals(out.get(guideId)), "the guide item opens " + (guideId == null ? null : out.get(guideId)));
        h.succeed();
    }
}
