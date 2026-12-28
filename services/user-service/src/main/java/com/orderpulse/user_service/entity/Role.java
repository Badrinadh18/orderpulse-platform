package com.orderpulse.user_service.entity;

// Stored as text ('ROLE_USER', 'ROLE_MANAGER', 'ROLE_ADMIN') in the 'role' column of the users table
public enum Role {
    ROLE_USER,     // Standard customer: browse products, place orders, view own order history
    ROLE_MANAGER,  // Operations manager: view all orders, update order status, manage product stock
    ROLE_ADMIN     // System administrator: full access, manage users, roles, and platform config
}
