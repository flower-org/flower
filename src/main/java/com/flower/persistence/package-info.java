/**
 * Flow persistence layer.
 *
 * <p>Kept isolated from the engine, as if it were a separate module: this package may use Flower's public
 * API and annotations, but nothing outside {@code com.flower.persistence} may reference it.
 *
 * <p>See flower/docs/persistence.md.
 */
package com.flower.persistence;
