package com.etheric.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * One requested scope as it is explained to the user on the consent screen.
 *
 * @param name raw scope value, e.g. {@code profile}
 * @param title short human-readable name; equals {@code name} for scopes Etheric cannot describe
 * @param explanation what the application actually receives
 * @param icon key the consent template maps to an inline SVG
 */
@RegisterForReflection
public record ConsentScope(String name, String title, String explanation, String icon) {
}
