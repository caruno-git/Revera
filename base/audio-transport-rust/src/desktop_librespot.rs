// SPDX-License-Identifier: GPL-3.0-only
//! Desktop Librespot session and encrypted Spotify audio streaming facade.

mod session;
mod status;
mod stream;

pub use session::{connect_access_token, connect_cached, disconnect, status};
pub use status::{format_panic_status, last_error};
pub use stream::open_track;
