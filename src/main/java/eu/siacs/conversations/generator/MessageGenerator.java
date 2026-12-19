package eu.siacs.conversations.generator;

import com.google.common.base.Strings;
import eu.siacs.conversations.crypto.axolotl.AxolotlService;
import eu.siacs.conversations.crypto.axolotl.XmppAxolotlMessage;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.utils.MessageUtils;
import eu.siacs.conversations.xml.Namespace;
import eu.siacs.conversations.xmpp.Jid;
import im.conversations.android.xmpp.model.correction.Replace;
import im.conversations.android.xmpp.model.fallback.Body;
import im.conversations.android.xmpp.model.fallback.Fallback;
import im.conversations.android.xmpp.model.file.File;
import im.conversations.android.xmpp.model.hints.Store;
import im.conversations.android.xmpp.model.markers.Markable;
import im.conversations.android.xmpp.model.oob.OutOfBandData;
import im.conversations.android.xmpp.model.reply.Reply;
import im.conversations.android.xmpp.model.sfs.FileSharing;
import im.conversations.android.xmpp.model.sfs.Sources;
import im.conversations.android.xmpp.model.unique.OriginId;
import im.conversations.android.xmpp.model.url.UrlData;

public class MessageGenerator extends AbstractGenerator {
    private static final String OMEMO_FALLBACK_MESSAGE =
            "I sent you an OMEMO encrypted message but your client doesn’t seem to support that."
                    + " Find more information on https://conversations.im/omemo";
    private static final String PGP_FALLBACK_MESSAGE =
            "I sent you a PGP encrypted message but your client doesn’t seem to support that.";

    public MessageGenerator(XmppConnectionService service) {
        super(service);
    }

    private im.conversations.android.xmpp.model.stanza.Message preparePacket(
            final Message message) {
        Conversation conversation = (Conversation) message.getConversation();
        Account account = conversation.getAccount();
        im.conversations.android.xmpp.model.stanza.Message packet =
                new im.conversations.android.xmpp.model.stanza.Message();
        final boolean isWithSelf = conversation.getContact().isSelf();
        if (conversation.getMode() == Conversation.MODE_SINGLE) {
            packet.setTo(message.getCounterpart());
            packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.CHAT);
            if (!isWithSelf) {
                packet.addChild("request", "urn:xmpp:receipts");
            }
        } else if (message.isPrivateMessage()) {
            packet.setTo(message.getCounterpart());
            packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.CHAT);
            packet.addChild("x", "http://jabber.org/protocol/muc#user");
            packet.addChild("request", "urn:xmpp:receipts");
        } else {
            packet.setTo(message.getCounterpart().asBareJid());
            packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.GROUPCHAT);
        }
        if (conversation.isSingleOrPrivateAndNonAnonymous() && !message.isPrivateMessage()) {
            packet.addExtension(new Markable());
        }
        packet.setFrom(account.getJid());
        packet.setId(message.getUuid());
        if (conversation.getMode() == Conversational.MODE_MULTI
                && !message.isPrivateMessage()
                && !conversation.getMucOptions().stableId()) {
            packet.addExtension(new OriginId(message.getUuid()));
        }
        if (message.edited()) {
            packet.addExtension(new Replace(message.getMessageId()));
        }
        final String replyToId = message.getReplyToId();
        if (!Strings.isNullOrEmpty(replyToId)) {
            final Jid replyToJid = message.getReplyToJid();
            packet.addExtension(
                    new Reply(replyToJid == null ? null : replyToJid.toString(), replyToId));
        }
        if ("vibrate".equals(message.getNotifyMode())) {
            packet.addChild("notify", "urn:custom:notify").setAttribute("mode", "vibrate");
        }
        return packet;
    }

    public im.conversations.android.xmpp.model.stanza.Message generateAxolotlChat(
            Message message, XmppAxolotlMessage axolotlMessage) {
        im.conversations.android.xmpp.model.stanza.Message packet = preparePacket(message);
        if (axolotlMessage == null) {
            return null;
        }
        packet.setAxolotlMessage(axolotlMessage.toElement());
        packet.setBody(OMEMO_FALLBACK_MESSAGE);
        packet.addExtension(new Store());
        packet.addChild("encryption", "urn:xmpp:eme:0")
                .setAttribute("name", "OMEMO")
                .setAttribute("namespace", AxolotlService.PEP_PREFIX);
        return packet;
    }

    public im.conversations.android.xmpp.model.stanza.Message generateKeyTransportMessage(
            Jid to, XmppAxolotlMessage axolotlMessage) {
        im.conversations.android.xmpp.model.stanza.Message packet =
                new im.conversations.android.xmpp.model.stanza.Message();
        packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.CHAT);
        packet.setTo(to);
        packet.setAxolotlMessage(axolotlMessage.toElement());
        packet.addChild(new Store());
        return packet;
    }

    public im.conversations.android.xmpp.model.stanza.Message generateChat(final Message message) {
        final im.conversations.android.xmpp.model.stanza.Message packet = preparePacket(message);
        final String content;
        if (message.hasFileOnRemoteHost()) {
            final Message.FileParams fileParams = message.getFileParams();
            content = fileParams.url;
            packet.addExtension(new OutOfBandData(fileParams.url));
            final var fileSharing = packet.addExtension(new FileSharing());
            fileSharing.setDisposition(FileSharing.Disposition.INLINE);
            final var fileMetadata = fileSharing.addExtension(new File());
            final var relativeFilePath = message.getRelativeFilePath();
            final var height = fileParams.height;
            final var width = fileParams.width;
            final var mime = message.getMimeType();
            if (mime != null) {
                fileMetadata.setMediaType(mime);
            }
            if (relativeFilePath != null) {
                fileMetadata.setFileName(relativeFilePath.file().getName());
            }
            fileMetadata.setFileSize(fileParams.size);
            if (height > 0 && width > 0) {
                fileMetadata.setDimensions(width, height);
            }
            fileSharing.addExtension(new Sources()).addExtension(new UrlData(fileParams.url));
            packet.addExtension(new Fallback(FileSharing.class, new Body()));
        } else {
            content = message.getBody();
        }
        final var replyFallbackPrefix =
                message.hasFileOnRemoteHost() ? null : replyFallbackPrefix(message);
        if (replyFallbackPrefix == null) {
            packet.setBody(content);
        } else {
            // XEP-0461: prepend a quoted line for clients without reply support and
            // mark it as fallback (XEP-0428) so supporting clients can strip it again
            packet.setBody(replyFallbackPrefix + content);
            final var fallbackBody = new Body();
            fallbackBody.setAttribute("start", "0");
            fallbackBody.setAttribute(
                    "end",
                    String.valueOf(
                            replyFallbackPrefix.codePointCount(
                                    0, replyFallbackPrefix.length())));
            packet.addExtension(new Fallback(Reply.class, fallbackBody));
        }
        return packet;
    }

    private String replyFallbackPrefix(final Message message) {
        final String replyToId = message.getReplyToId();
        if (Strings.isNullOrEmpty(replyToId)) {
            return null;
        }
        final var conversation = message.getConversation();
        if (!(conversation instanceof Conversation c)) {
            return null;
        }
        final var original = c.findReplyOrigin(replyToId);
        if (original == null) {
            return null;
        }
        if (original.isDeleted()
                || original.isFileOrImage()
                || !MessageUtils.isQuoteableEncryption(original)) {
            // never leak ciphertext, decryption placeholders, file URLs or retracted
            // text into a plain text fallback; XEP-0461 permits sending <reply>
            // without <fallback>
            return null;
        }
        final var quote = MessageUtils.prepareQuote(original);
        final var lines = quote.split("\n");
        if (lines.length == 0 || lines[0].isEmpty()) {
            return null;
        }
        return "> " + lines[0] + "\n";
    }

    public im.conversations.android.xmpp.model.stanza.Message generatePgpChat(Message message) {
        final im.conversations.android.xmpp.model.stanza.Message packet = preparePacket(message);
        if (message.hasFileOnRemoteHost()) {
            Message.FileParams fileParams = message.getFileParams();
            final String url = fileParams.url;
            packet.setBody(url);
            packet.addChild("x", Namespace.OOB).addChild("url").setContent(url);
        } else {
            packet.setBody(PGP_FALLBACK_MESSAGE);
            if (message.getEncryption() == Message.ENCRYPTION_DECRYPTED) {
                packet.addChild("x", "jabber:x:encrypted").setContent(message.getEncryptedBody());
            } else if (message.getEncryption() == Message.ENCRYPTION_PGP) {
                packet.addChild("x", "jabber:x:encrypted").setContent(message.getBody());
            }
            packet.addChild("encryption", "urn:xmpp:eme:0")
                    .setAttribute("namespace", "jabber:x:encrypted");
        }
        return packet;
    }
}
