TerraMine Resource Pack — Minecraft Java 1.20.1

This is an initial working resource-pack structure with 12 hand-authored,
palette-based pixel-art coin icons (32x32 PNG).

Coin item mapping (base item: minecraft:gold_nugget):
- CustomModelData 1001: Земляной жетон (earth_token)
- CustomModelData 1002: Каменная монета (stone_coin)
- CustomModelData 1003: Песчаный динарий (sand_dinar)
- CustomModelData 1004: Лесная крона (forest_crown)
- CustomModelData 1005: Ледяной кристалл (ice_crystal)
- CustomModelData 1006: Подземный осколок (cave_shard)
- CustomModelData 1007: Незеритовая марка (nether_mark)
- CustomModelData 1008: Изумрудный лист (jungle_leaf)
- CustomModelData 1009: Глубинная печать (deep_seal)
- CustomModelData 1010: Кристальная искра (crystal_spark)
- CustomModelData 1011: Древний талер (ancient_taler)
- CustomModelData 1012: Артефактная монета (artifact_coin)

Plugin integration:
- Give each coin as minecraft:gold_nugget with its matching CustomModelData.
- Keep the hidden unique currency ID in PersistentDataContainer as specified
  in the TerraMine plugin design. CustomModelData is visual identification,
  not anti-forgery protection.

This ZIP is not yet hosted. To enable automatic server download, upload this
ZIP to an HTTPS host and configure the real URL and SHA-1 in Paper/server setup.