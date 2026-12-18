# Отложенные сообщения (Scheduled Messages)

Фича «отправить сообщение в заданное время»: сообщение сохраняется **на сервере** и
доставляется адресату в указанный момент, даже если отправитель оффлайн, приложение
закрыто или устройство выключено.

Реализация состоит из двух частей:

| Часть | Где |
|---|---|
| Серверный модуль Prosody | [`scheduled_messages.lua`](../scheduled_messages.lua) (копируется на сервер как `mod_scheduled_messages.lua`) |
| Клиент (это приложение) | UI планирования + работа с IQ, см. раздел «Клиент» |

Namespace: `urn:custom:scheduled` (стандарта для отложенных сообщений в XMPP нет,
схема собственная).

## Как это работает

1. Клиент отправляет на **свой bare JID** IQ set с вложенным `<message>` и временем
   доставки `deliver_at` (unix epoch, UTC).
2. Сервер сохраняет станзу в map-store `scheduled_messages` и ставит таймер.
3. В момент `deliver_at` сервер отправляет сохранённую станзу через обычный роутинг.
   Поэтому работают все стандартные механизмы: offline-хранилище (`mod_offline`),
   MAM, message carbons (на стороне получателя).
4. Отправителю не нужно быть онлайн: `from` подставляется сервером из JID владельца,
   подделать отправителя через эту схему нельзя.

E2E-шифрование не ломается: OMEMO (`<encrypted xmlns="eu.siacs.conversations.axolotl">`)
и OpenPGP (`<x xmlns="jabber:x:encrypted">`) сохраняются как непрозрачная полезная
нагрузка. В списке отложенных вместо текста показывается плейсхолдер `[Encrypted OMEMO]`.

**Ограничение OMEMO:** сообщение шифруется на устройства получателя, известные на
момент планирования. Если у получателя появится новое устройство до доставки — оно
это сообщение расшифровать не сможет.

## Протокол

### Запланировать — IQ set

```xml
<iq type="set" to="alice@example.org" id="sched1">
  <schedule xmlns="urn:custom:scheduled" deliver_at="1731945600">
    <message to="bob@example.org" type="chat">
      <body>С днём рождения!</body>
    </message>
  </schedule>
</iq>
```

Успех:

```xml
<iq type="result" id="sched1">
  <schedule xmlns="urn:custom:scheduled" id="msg-uuid"/>
</iq>
```

Требования к `<message>`: обязательный непустой валидный `to` (проверяется
`jid.prep`), явный `xmlns='jabber:client'` либо его отсутствие. `id` можно не
задавать — сервер сгенерирует UUID и вернёт его.

Ошибки:

| Условие | Ответ |
|---|---|
| IQ адресован не на свой bare JID | `<forbidden/>` |
| `deliver_at` отсутствует / NaN / inf | `<bad-request/>` |
| `deliver_at` в прошлом или дальше года | `<bad-request/>` |
| Невалидный/пустой `to`, нет `<message>` | `<bad-request/>` |
| `id` совпадает с существующим отложенным | `<conflict/>` |
| Больше 100 отложенных у пользователя | `<resource-constraint/>` |
| Станза больше 256 КБ | `<not-acceptable/>` |

### Список отложенных — IQ get

```xml
<iq type="get" to="alice@example.org" id="list1">
  <query xmlns="urn:custom:scheduled"/>
</iq>
```

С фильтром по получателю: `<query xmlns="urn:custom:scheduled" jid="bob@example.org"/>`.

Ответ — `<item>` отсортированы по `deliver_at` (ближайшие сверху):

```xml
<iq type="result" id="list1">
  <query xmlns="urn:custom:scheduled">
    <item id="msg-uuid" to="bob@example.org"
          deliver_at="1731945600" preview="С днём рождения!"/>
  </query>
</iq>
```

`preview` — первые 120 символов body, либо `[Encrypted OMEMO]` / `[Encrypted PGP]`,
либо пустая строка.

### Отменить — IQ set

```xml
<iq type="set" to="alice@example.org" id="cancel1">
  <cancel xmlns="urn:custom:scheduled" id="msg-uuid"/>
</iq>
```

Ошибки: `<bad-request/>` (нет `id`), `<item-not-found/>` (уже доставлено/отменено).

## Сервер: установка и настройка

1. Скопировать [`scheduled_messages.lua`](../scheduled_messages.lua) на сервер:

   ```sh
   install -m 644 scheduled_messages.lua \
     /usr/lib/prosody/modules/mod_scheduled_messages.lua
   ```

   (или в каталог из `plugin_paths` в конфиге).

2. Включить в нужном `VirtualHost`:

   ```lua
   VirtualHost "example.org"
     modules_enabled = { "scheduled_messages" }
   ```

3. `prosodyctl check && prosodyctl restart`. Если на момент рестарта есть
   отложенные сообщения, в логе появится
   `Restored N scheduled message(s) for host example.org` — таймеры
   восстанавливаются из хранилища, просроченные доставляются сразу
   (растянуто, не штормом).

4. Проверить, что фича видна в disco#info хоста: `urn:custom:scheduled`.

Хранилище — map-store `scheduled_messages`. Можно назначить отдельный бэкенд:

```lua
storage = {
  scheduled_messages = "sql"; -- или "internal" (по умолчанию)
}
```

Лимиты (константы в начале модуля): горизонт 1 год, 100 сообщений на
пользователя, 256 КБ на станзу.

## Сервер: проверка накопления пустых записей

`store:set(user, key, nil)` должен удалять ключ так, чтобы у бэкенда не оставались
«пустые» пользователи — иначе `module.load` со временем замедлится
(в `module.load` модуль итерирует `store:users()` и делает `store:get()` по каждому).

**SQL-бэкенд:** ключи — строки в таблице `prosody`, `users()` возвращает `DISTINCT`
по фактически существующим строкам, пустые пользователи не накапливаются. Проверить:

```sql
SELECT "user", count(*) FROM prosody
WHERE "store"='scheduled_messages' AND "host"='example.org'
GROUP BY "user";
```

**internal-бэкенд (datamanager):** данные лежат в файлах
`/var/lib/prosody/<host>/scheduled_messages.<user>.dat`. Проверка:

1. Запланировать сообщение (XML-консоль в Gajim/Profanity, см. ниже).
2. `ls /var/lib/prosody/example.org/ | grep scheduled_messages` — появится
   файл `scheduled_messages.<user>.dat`.
3. Отменить сообщение через `<cancel/>`.
4. Посмотреть на файл снова:
   - файл исчез — бэкенд чистится, всё хорошо;
   - файл остался с содержимым `return { };` — пустые записи копятся. Тогда
     нужна периодическая чистка (cron по файлам) или доработка модуля
     (логирование/чистка пустых map в `module.load`).

## Клиент (это приложение)

Что нужно реализовать в форке:

- **Определение поддержки:** disco#info на свой сервер; если фича
  `urn:custom:scheduled` отсутствует — прятать UI планирования.
- **UI планирования:** пункт «Отправить в…» (long-press меню / attach),
  выбор даты-времени; `deliver_at` = unix epoch UTC.
- **Отправка:** IQ set на свой bare JID с вложенным `<message>` — тот же
  станз-объект, что при обычной отправке (включая OMEMO `<encrypted>`).
  При ошибке `conflict` — перегенерировать `id` и повторить;
  `resource-constraint` — показать пользователю.
- **Экран «Отложенные»:** IQ get `<query/>` (с фильтром по JID чата),
  список из `item` (время, получатель, preview), свайп/кнопка «Отменить»
  → IQ set `<cancel id=…/>`; `item-not-found` трактовать как «уже доставлено».
- **После доставки** сообщение приходит как обычный `<message>` от bare JID
  отправителя; на других устройствах отправителя копии может не быть
  (carbons в этой схеме не гарантированы) — при открытии экрана «Отложенные»
  просто обновлять список по `<query/>`.

## Ручной тест (XML-консоль)

В Gajim/Profanity (или любой клиент с XML-консолью), под учёткой `alice@example.org`:

```xml
<!-- 1. Запланировать на +2 минуты -->
<iq type="set" to="alice@example.org" id="t1">
  <schedule xmlns="urn:custom:scheduled" deliver_at="1731945660">
    <message to="bob@example.org" type="chat"><body>test scheduled</body></message>
  </schedule>
</iq>

<!-- 2. Список -->
<iq type="get" to="alice@example.org" id="t2">
  <query xmlns="urn:custom:scheduled"/>
</iq>

<!-- 3. Отмена (если не ждём доставки) -->
<iq type="set" to="alice@example.org" id="t3">
  <cancel xmlns="urn:custom:scheduled" id="ID_ИЗ_ОТВЕТА_НА_t1"/>
</iq>
```

Затем: проверить доставку `bob` в указанное время, доставку просроченных после
`prosodyctl restart`, и отсутствие сообщения у `bob` после отмены.