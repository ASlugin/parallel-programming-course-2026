# Лабораторная работа 3 — этап 2

## Условия и методика

Blocking использует пул обычных потоков и AirlineClient.get(); Async — getAsync(), CompletableFuture и 4 потока продолжений. Дедлайн — 300 мс, запас на завершение — 25 мс; обе версии ограничивают запросы по авиакомпаниям и отменяют оставшиеся запросы.

Lenovo 21MS, Intel Core Ultra 7 155H (16 ядер / 22 логических CPU), 31,3 ГиБ RAM; Windows 10 Enterprise LTSC 10.0.19044, OpenJDK 21+35-2513. Heap: стенд 2 ГиБ, мок 3 ГиБ; localhost:17713, 8 соединений, питание Balanced.

Частоты от 25 поисков/с с шагом 25, до первого fails включительно. На каждой частоте: 3 независимых прогона, 5 с прогрева + 20 с измерения; при смешанном результате — ещё 2 прогона. Измерения последовательные, в двух сеансах на одной машине.

Стабильность требует 3/3 HOLDS: p99≤300 мс, late≤1%, answered≥98%, wrong=orphans=LIMIT=0. На графиках — медианы и min–max; в CSV — все повторы и суммы ошибок. Всего 248 обычных прогонов и 10 диагностических.

## Результаты

| Конфигурация | Максимум 3/3 HOLDS, поиск/с | Первый fails, поиск/с | Причина (ошибки суммарно) |
|---|---:|---:|---|
| Blocking, pool=200 | 50 | 75 | answered<98% |
| Blocking, pool=400 | 125 | 150 | answered<98% |
| Blocking, pool=800 | 250 | 275 | answered<98% |
| Blocking, pool=1000 | 225 | 250 | wrong=1 |
| Blocking, pool=1200 | 150 | 175 | wrong=2 |
| Blocking, pool=1400 | 200 | 225 | wrong=2 |
| Blocking, pool=1600 | 75 | 100 | orphans=1 |
| Blocking, pool=1800 | 225 | 250 | wrong=2 |
| Blocking, pool=2000 | 150 | 175 | wrong=4 |
| Async, callbacks=4 | 250 | 275 | wrong=2 |

По обычным прогонам: **wrong=13**, **orphans=1**, **LIMIT=0**. Дополнительные удачные повторы не отменяют fails основного прогона.

## Графики

Показаны Blocking с пулами 200, 400, 800 и полная серия Async. Остальные блокирующие серии исключены из графиков из-за wrong/orphans, но сохранены в таблице и CSV. Крест — первый fails; у Async это 275 поисков/с, wrong=2.

### p99 latency

![p99](figures/p99.png)

Медианы p99 всех показанных точек ниже 300 мс. Проходящей задержки недостаточно для HOLDS.

### Отвеченные ключи

![answered](figures/answered.png)

При насыщении блокирующего пула answered падает ниже 98%. Async на 275 не прошёл из-за wrong, хотя медиана answered равна 98,73%.

### p50 latency

![p50](figures/p50.png)

На перегрузке медиана Blocking приближается к 280 мс. Поиски чаще заканчиваются по истечении бюджета ожидания.

### Опоздания

![late](figures/late.png)

Медианы late проходят порог 1%. Отрезки показывают разброс между прогонами.

### Неполные поиски

![partial](figures/partial.png)

partial считается по поискам, answered — по уникальным ключам. Поэтому partial не равен 100−answered.

### Количество потоков

![threads](figures/threads.png)

При 25 поисках/с: Blocking, pool=200 — 226, Blocking, pool=400 — 426, Blocking, pool=800 — 826, Async, callbacks=4 — 23 потоков JVM. Async не занимает отдельный поток на каждый сетевой запрос.

### Оперативная память

![memory](figures/memory.png)

При 25 поисках/с: Blocking, pool=200 — 553 МиБ, Blocking, pool=400 — 568 МиБ, Blocking, pool=800 — 589 МиБ, Async, callbacks=4 — 528 МиБ. Измерен пик рабочего набора Windows каждые 0,5 с; rssMB стенда на Windows недоступен.

### Максимальная стабильная частота

![capacity](figures/capacity.png)

Blocking с пулом 800 и Async выдержали 250 поисков/с. На 275 Blocking теряет полноту ответов, Async получает wrong=2.

## Выводы

Удвоение пула 200→400 повысило стабильную частоту 50→125 поисков/с. Пулы 1000–2000 остановлены из-за ошибок корректности; их чистый предел производительности не установлен.

Закон Литтла: rate≈P/(K·W). При K≈37,4 запроса/поиск и W≈78–81 мс сетевого ожидания оценки для пулов 200/400/800 — 68/132/273 поисков/с. Они согласуются с измеренными границами; диагностические снимки подтверждают занятость этих пулов на перегрузке.

wrong — UNPRICED при зарегистрированных мок-сервисом ответах; orphan — несвоевременная отмена. Гонка ответа с отменой и задержки доставки — возможные причины, точная причина обычных сбоев не установлена. У Async снимки не показали насыщения пула продолжений; вклад квот авиакомпаний и очередей отдельно не измерен.

Диагностика с jcmd дала 364 wrong; на больших пулах паузы достигали 67–202 мс. Она вмешивается в работу JVM и не включена в основные медианы. Подробные замеры — в [диагностических CSV](support/data/diagnostic_runs.csv).

## Воспроизведение

```bash
# Из lab3; .sh запускаются в Git Bash
cd student-java
./build.sh
javac --release 21 -d mock/out mock/src/lab3mock/Mock.java src/lab3/Pricing.java src/lab3/Schedule.java src/lab3/Flight.java src/lab3/PriceKey.java
cd ..
python results/stage2/support/run_experiments.py --config all
python results/stage2/support/diagnose.py --config all
.venv-stage1/Scripts/python.exe results/stage2/support/plot_results.py
python results/stage2/support/write_report.py
.venv-stage1/Scripts/python.exe results/stage2/support/verify_results.py
```

Измерения продолжаются по сохранённым CSV; новый эксперимент запускайте в копии без прежних support/data и support/logs. Мок запускается и останавливается скриптами. Только графики: plot_results.py --plots-only; достаточно CSV и matplotlib из [requirements.txt](support/requirements.txt).

[Все прогоны](support/data/runs.csv) · [Медианы и суммы ошибок](support/data/summary.csv) · [Данные графиков](support/data/plot_summary.csv) · [Логи](support/logs/) · [Окружение](support/data/environment.json) · [Проверка воспроизводимости](support/data/reproducibility.json).
