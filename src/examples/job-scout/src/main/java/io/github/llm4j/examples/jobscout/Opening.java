package io.github.llm4j.examples.jobscout;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One job opening, as read from a job page.
 *
 * @param id a stable id, made from the page's address
 * @param source where it came from: {@code alert} (a job-alert mail) or {@code recruiter} (a recruiter wrote)
 * @param contact where an application goes
 * @param details the page's own words about the role (on-call, office days, the company's line of business)
 * @param requirements the skills the page asks for, lower case
 */
public record Opening(
        String id,
        String title,
        String company,
        String location,
        String level,
        String source,
        String contact,
        String details,
        List<String> requirements) {

    public Opening {
        requirements = List.copyOf(requirements);
    }

    /** Who to greet: the recruiter's first name, or empty for a careers address. */
    String greet() {
        if (!source.equals("recruiter")) return "";
        String who = contact.substring(0, Math.max(0, contact.indexOf('@')));
        return who.isEmpty() ? "" : Character.toUpperCase(who.charAt(0)) + who.substring(1);
    }

    /** The opening as the workflow sees it, with its fit against the master data (0 to 100). */
    Map<String, Object> asMap(int fit) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("title", title);
        m.put("company", company);
        m.put("location", location);
        m.put("level", level);
        m.put("source", source);
        m.put("contact", contact);
        m.put("greet", greet());
        m.put("details", details);
        m.put("requirements", String.join(", ", requirements));
        m.put("fit", fit);
        return m;
    }
}
