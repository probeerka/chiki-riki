-- mod_scheduled_messages.lua
-- Поддержка отложенных сообщений (xmlns="urn:custom:scheduled")
--
-- Установка: скопировать в каталог модулей Prosody (например,
-- /usr/lib/prosody/modules/ или custom_plugins) и включить
-- в VirtualHost:  modules_enabled = { "scheduled_messages" }

local st = require "util.stanza";
local jid_bare = require "util.jid".bare;
local jid_prep = require "util.jid".prep;
local jid_split = require "util.jid".split;
local xml = require "util.xml";
local uuid_gen = require "util.uuid".generate;
local os_time = os.time;

local XMLNS = "urn:custom:scheduled";
local OMEMO_XMLNS = "eu.siacs.conversations.axolotl";
local PGP_XMLNS = "jabber:x:encrypted";

-- Ограничения (защита от распухания store и вечных таймеров)
local MAX_HORIZON = 365 * 24 * 3600; -- не дальше чем на год вперёд
local MAX_MESSAGES_PER_USER = 100;   -- максимум отложенных на пользователя
local MAX_STANZA_SIZE = 256 * 1024;  -- максимум размера сохраняемой станзы

local store = module:open_store("scheduled_messages", "map");
local timers = {}; -- timers[user_bare_jid][msg_id] = timer_handle

-- Анонсируем фичу в Service Discovery (disco#info)
module:add_feature(XMLNS);

local function extract_preview(msg_stanza)
    if msg_stanza:get_child("encrypted", OMEMO_XMLNS) then
        return "[Encrypted OMEMO]";
    end
    if msg_stanza:get_child("x", PGP_XMLNS) then
        return "[Encrypted PGP]";
    end
    local body = msg_stanza:get_child_text("body");
    if body and #body > 0 then
        if #body > 120 then
            return body:sub(1, 117) .. "...";
        end
        return body;
    end
    return "";
end

local function cancel_timer(user_jid, msg_id)
    if timers[user_jid] then
        if timers[user_jid][msg_id] then
            timers[user_jid][msg_id]:stop();
            timers[user_jid][msg_id] = nil;
        end
        if not next(timers[user_jid]) then
            timers[user_jid] = nil; -- не копим пустые таблицы
        end
    end
end

local function deliver_message(user_jid, msg_id)
    local username = jid_split(user_jid);
    if not username then return; end

    cancel_timer(user_jid, msg_id);

    local item = store:get(username, msg_id);
    if not item or not item.stanza then
        return;
    end

    -- Парсим ДО удаления из хранилища, чтобы не потерять сообщение при сбое парсинга
    local parsed, err = xml.parse(item.stanza);
    if not parsed then
        module:log("error", "Failed to parse stored scheduled message %s for %s: %s", msg_id, user_jid, tostring(err));
        store:set(username, msg_id, nil); -- битую запись не оставляем
        return;
    end

    -- Удаляем из хранилища до отправки, чтобы избежать дублей при сбое.
    -- NOTE: проверьте на вашем бэкенде (internal/sql), что set(key, nil)
    -- действительно удаляет ключ, а не оставляет пустую запись пользователя:
    -- иначе store:users() ниже будет со временем замедляться
    store:set(username, msg_id, nil);

    -- xml.parse уже возвращает станзу, preserialize/deserialize не нужен
    local out_stanza = parsed;
    out_stanza.attr.from = user_jid;

    module:log("debug", "Delivering scheduled message %s from %s to %s", msg_id, user_jid, tostring(out_stanza.attr.to));
    module:send(out_stanza);
end

-- Счётчик для растягивания доставки просроченных сообщений (после рестарта)
local overdue_seq = 0;

local function arm_timer(user_jid, msg_id, deliver_at)
    cancel_timer(user_jid, msg_id);

    local delay = deliver_at - os_time();
    if delay <= 0 then
        -- Время уже наступило/прошло (например, после рестарта):
        -- отправляем почти сразу, но растягиваем, чтобы не было шторма
        overdue_seq = overdue_seq % 100 + 1;
        delay = 0.05 * overdue_seq;
    end

    timers[user_jid] = timers[user_jid] or {};
    timers[user_jid][msg_id] = module:add_timer(delay, function()
        deliver_message(user_jid, msg_id);
    end);
end

-- Проверка прав доступа (клиент может управлять только своим bare JID)
local function check_auth(event)
    local origin, stanza = event.origin, event.stanza;
    local from_bare = jid_bare(stanza.attr.from);
    -- IQ может прийти без 'to' (адресован себе) — тогда считаем адресатом from_bare
    local to_bare = (stanza.attr.to and jid_bare(stanza.attr.to)) or from_bare;

    if not from_bare or from_bare ~= to_bare then
        origin.send(st.error_reply(stanza, "auth", "forbidden"));
        return nil;
    end

    local username, host = jid_split(from_bare);
    if host ~= module.host or not username then
        origin.send(st.error_reply(stanza, "cancel", "not-allowed"));
        return nil;
    end

    return from_bare, username;
end

-- 1 & 3. Обработка IQ SET: <schedule> и <cancel>
module:hook("iq-set/bare/" .. XMLNS .. ":schedule", function(event)
    local origin, stanza = event.origin, event.stanza;
    local user_jid, username = check_auth(event);
    if not user_jid then return true; end

    local schedule_el = stanza:get_child("schedule", XMLNS);
    local deliver_at = tonumber(schedule_el and schedule_el.attr.deliver_at);

    -- deliver_at: число, не NaN/inf, в будущем, не дальше MAX_HORIZON
    if not deliver_at or deliver_at ~= deliver_at or deliver_at == math.huge then
        origin.send(st.error_reply(stanza, "modify", "bad-request", "Invalid deliver_at"));
        return true;
    end

    local now = os_time();
    if deliver_at <= now then
        origin.send(st.error_reply(stanza, "modify", "bad-request", "deliver_at must be in the future"));
        return true;
    end
    if deliver_at - now > MAX_HORIZON then
        origin.send(st.error_reply(stanza, "modify", "bad-request", "deliver_at is too far in the future"));
        return true;
    end

    -- Принимаем <message> с явным xmlns='jabber:client' или вовсе без xmlns
    -- (унаследованный urn:custom:scheduled), но не произвольные namespace
    local msg_stanza = schedule_el:get_child("message", "jabber:client");
    if not msg_stanza then
        local fallback = schedule_el:get_child("message");
        if fallback and fallback.attr.xmlns == nil then
            msg_stanza = fallback;
        end
    end

    -- Валидируем 'to' сразу (jid.prep): в момент срабатывания таймера
    -- отправлять ошибку отправителю уже поздно
    local to_jid = msg_stanza and msg_stanza.attr.to and jid_prep(msg_stanza.attr.to);
    if not to_jid or to_jid == "" then
        origin.send(st.error_reply(stanza, "modify", "bad-request", "Invalid or missing 'to' in message stanza"));
        return true;
    end
    local _, to_host = jid_split(to_jid);
    if not to_host then
        origin.send(st.error_reply(stanza, "modify", "bad-request", "Invalid 'to' JID"));
        return true;
    end

    -- Лимит количества отложенных сообщений на пользователя
    local all_items = store:get(username);
    local count = 0;
    if all_items then
        for _ in pairs(all_items) do count = count + 1; end
    end
    if count >= MAX_MESSAGES_PER_USER then
        origin.send(st.error_reply(stanza, "wait", "resource-constraint", "Too many scheduled messages"));
        return true;
    end

    local msg_id = msg_stanza.attr.id;
    if not msg_id or msg_id == "" then
        msg_id = uuid_gen();
        msg_stanza.attr.id = msg_id;
    end

    -- Не даём клиентскому id молча перезаписать существующую отложенную отправку
    if store:get(username, msg_id) then
        origin.send(st.error_reply(stanza, "cancel", "conflict"));
        return true;
    end

    -- Очищаем xmlns='jabber:client' при сериализации, чтобы не мешать роутингу;
    -- 'to' нормализуем через jid.prep, чтобы роутер не споткнулся при доставке
    local msg_clone = st.clone(msg_stanza);
    msg_clone.attr.xmlns = nil;
    msg_clone.attr.to = to_jid;

    local stanza_str = tostring(msg_clone);
    if #stanza_str > MAX_STANZA_SIZE then
        origin.send(st.error_reply(stanza, "modify", "not-acceptable", "Message stanza too large"));
        return true;
    end

    local record = {
        id = msg_id,
        to = jid_bare(to_jid),
        deliver_at = deliver_at,
        preview = extract_preview(msg_clone),
        stanza = stanza_str,
    };

    local ok, err = store:set(username, msg_id, record);
    if not ok then
        module:log("error", "Failed to save scheduled message for %s: %s", user_jid, tostring(err));
        origin.send(st.error_reply(stanza, "wait", "internal-server-error"));
        return true;
    end

    arm_timer(user_jid, msg_id, deliver_at);

    local reply = st.reply(stanza):tag("schedule", { xmlns = XMLNS, id = msg_id }):up();
    origin.send(reply);
    return true;
end);

module:hook("iq-set/bare/" .. XMLNS .. ":cancel", function(event)
    local origin, stanza = event.origin, event.stanza;
    local user_jid, username = check_auth(event);
    if not user_jid then return true; end

    local cancel_el = stanza:get_child("cancel", XMLNS);
    local msg_id = cancel_el and cancel_el.attr.id;

    if not msg_id or msg_id == "" then
        origin.send(st.error_reply(stanza, "modify", "bad-request", "Missing id attribute"));
        return true;
    end

    local existing = store:get(username, msg_id);
    if not existing then
        origin.send(st.error_reply(stanza, "cancel", "item-not-found"));
        return true;
    end

    cancel_timer(user_jid, msg_id);
    store:set(username, msg_id, nil);

    origin.send(st.reply(stanza));
    return true;
end);

-- 2. Обработка IQ GET: <query>
module:hook("iq-get/bare/" .. XMLNS .. ":query", function(event)
    local origin, stanza = event.origin, event.stanza;
    local user_jid, username = check_auth(event);
    if not user_jid then return true; end

    local query_el = stanza:get_child("query", XMLNS);
    local filter_jid = query_el and query_el.attr.jid and jid_bare(query_el.attr.jid);

    -- st.reply():tag() возвращает дочерний элемент (query), а не iq;
    -- отправлять клиенту нужно именно iq, поэтому держим их отдельно
    local reply = st.reply(stanza);
    local query = reply:tag("query", { xmlns = XMLNS });
    local all_items = store:get(username);

    if all_items then
        -- Сортируем по времени доставки (ближайшие сверху)
        local sorted = {};
        for id, item in pairs(all_items) do
            if type(item) == "table" and item.to and item.deliver_at then
                if not filter_jid or item.to == filter_jid then
                    table.insert(sorted, item);
                end
            end
        end
        table.sort(sorted, function(a, b) return a.deliver_at < b.deliver_at; end);

        for _, item in ipairs(sorted) do
            query:tag("item", {
                id = item.id,
                to = item.to,
                deliver_at = tostring(item.deliver_at),
                preview = item.preview or "",
            }):up();
        end
    end

    origin.send(reply);
    return true;
end);

-- Восстановление таймеров при загрузке/рестарте модуля
function module.load()
    if not store.users then
        module:log("warn", "Storage backend does not support listing users; timers will not be restored across restarts");
        return;
    end

    local restored = 0;
    for username in store:users() do
        local user_jid = username .. "@" .. module.host;
        local items = store:get(username);
        -- Пустые/битые записи пропускаем дёшево, но сам факт их наличия
        -- означает, что бэкенд не удаляет пользователя при опустении map —
        -- см. NOTE у store:set(...) в deliver_message
        if items then
            for msg_id, item in pairs(items) do
                if type(item) == "table" and item.deliver_at then
                    arm_timer(user_jid, msg_id, item.deliver_at);
                    restored = restored + 1;
                end
            end
        end
    end
    if restored > 0 then
        module:log("info", "Restored %d scheduled message(s) for host %s", restored, module.host);
    end
end

-- Очистка таймеров при выгрузке модуля
-- (module:add_timer чистит их сам, но таблицу timers сбросим явно)
function module.unload()
    for user_jid, user_timers in pairs(timers) do
        for msg_id, timer in pairs(user_timers) do
            timer:stop();
        end
    end
    timers = {};
end