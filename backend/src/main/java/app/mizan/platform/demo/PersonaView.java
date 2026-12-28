package app.mizan.platform.demo;

/**
 * A persona of the demo company: a card on the login page and an entry in the persona switcher.
 *
 * @param key         persona key, sent to {@code POST /api/auth/demo-login}
 * @param displayName person's name
 * @param title       job title
 * @param description one sentence on what this persona does in the demo
 * @param app         {@code backoffice} (finance staff) or {@code portal} (employees and suppliers, R2a)
 * @param available   whether the persona can sign in now; portal personas cannot until R2a
 */
public record PersonaView(String key, String displayName, String title, String description, String app,
        boolean available) {
}
