package com.example.schedulingsoftware.auth;

import org.springframework.mock.web.MockHttpServletRequest;

/** Test helper: what an Area Manager account may reach. */
public final class AreaManagerFilterAccess {

    private AreaManagerFilterAccess() {
    }

    public static boolean allowed(String method, String path) {
        return AreaManagerFilter.allowed(new MockHttpServletRequest(method, path));
    }
}
