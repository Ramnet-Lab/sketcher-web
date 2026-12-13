import { readFileSync, readdirSync, writeFileSync } from "node:fs";

const drawings = new URL("../drawings/", import.meta.url);
const catalogFile = new URL(
  "../reference/open-sketcher/android/app/src/main/assets/pastelki/catalog_bg.json",
  import.meta.url,
);
const catalog = JSON.parse(readFileSync(catalogFile, "utf8"));
const bySvg = new Map(catalog.items.map(item => [item.svg, item]));
const categories = {
  buzki: "Faces",
  dinozaury: "Dinosaurs",
  dom: "At Home",
  domki: "Houses",
  emocje: "Emotions",
  jedzenie: "Food",
  kosmos: "Space",
  maluchy: "Babies",
  morze: "Ocean",
  muzyka: "Music",
  natura: "Nature",
  owady: "Bugs",
  pojazdy: "Vehicles",
  sport: "Sports",
  swieta: "Holidays",
  ubrania: "Clothes",
  zabawki: "Toys",
  zwierzeta: "Animals",
};

function fileNames(directory, extension) {
  return readdirSync(new URL(directory, drawings), { withFileTypes: true })
    .filter(file => file.isFile() && file.name.endsWith(extension))
    .map(file => file.name)
    .sort();
}

function capitalize(text) {
  return text.charAt(0).toUpperCase() + text.slice(1);
}

const entries = [];
for (const file of fileNames("steps/", ".json")) {
  const id = file.slice(0, -".json".length);
  const src = `steps/${file}`;
  const drawing = JSON.parse(readFileSync(new URL(src, drawings), "utf8"));
  entries.push({
    id,
    title: drawing.title_en || capitalize(id.replace(/[-_]/g, " ")),
    category: "Step by step",
    kind: "steps",
    src,
    steps: drawing.steps.length,
  });
}

const folders = readdirSync(new URL("pastelki/svg/", drawings), { withFileTypes: true })
  .filter(file => file.isDirectory())
  .map(file => file.name)
  .sort();
for (const folder of folders) {
  for (const file of fileNames(`pastelki/svg/${folder}/`, ".svg")) {
    const slug = file.slice(0, -".svg".length);
    const path = `svg/${folder}/${file}`;
    const item = bySvg.get(path);
    entries.push({
      id: item?.id ?? `pk_${folder}_${slug}`,
      title: capitalize(item?.en?.trim() || slug.replace(/[-_]/g, " ")),
      category: categories[folder] ?? capitalize(folder.replace(/[-_]/g, " ")),
      kind: "svg",
      src: `pastelki/${path}`,
      steps: 1,
    });
  }
}

writeFileSync(new URL("manifest.json", drawings), JSON.stringify(entries, null, 2) + "\n");
