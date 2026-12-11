# TerraMine V2

Проект сервера Minecraft Java 1.20.1 на Paper. Основной модуль — TerraMineCore.

## Разработка
- Рабочая ветка: [v2-development](https://github.com/minecraftchatgptagainwork-a11y/TerraMine-V2/tree/v2-development)
- Главный чек-лист: [docs/PROJECT_MASTER_CHECKLIST.md](docs/PROJECT_MASTER_CHECKLIST.md)
- Техническое задание: [docs/TERRAMINE_V2_SPEC.md](docs/TERRAMINE_V2_SPEC.md)
- Журнал решений: [docs/TERRAMINE_V2_STATUS.txt](docs/TERRAMINE_V2_STATUS.txt)

## Интерфейс и ресурс-пак
- [Дизайн GUI](docs/GUI_DESIGN_RU.md)
- [Выдача ресурс-пака](docs/RESOURCE_PACK_SETUP_RU.md)
- [Анализ последнего архива сервера](docs/SERVER_ARCHIVE_REVIEW.md)

## Состав проекта
- `TerraMineCore/` — основной Java-плагин.
- `TerraMinePlugin/` — дополнительный модуль/прежний компонент проекта.
- `D.Mine/` — локальная панель управления сервером.
- `.github/workflows/` — проверка Java-сборки и Python-синтаксиса.

## Важно
Успешная сборка GitHub Actions подтверждает компиляцию исходников в данной ветке, но не заменяет тест на копии реального сервера. ZIP из локального сервера содержит более новый исходный код TerraMineCore 0.3.3 и JAR 0.3.4-GUI; перед заменой рабочего JAR требуется объединить локальные возможности с этой веткой. Подробности — в SERVER_ARCHIVE_REVIEW.md.

[Скачать ZIP исходников ветки](https://github.com/minecraftchatgptagainwork-a11y/TerraMine-V2/archive/refs/heads/v2-development.zip)
