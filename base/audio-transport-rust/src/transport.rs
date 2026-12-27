// SPDX-License-Identifier: GPL-3.0-only
//! Blocking HTTPS byte-range transport for audio CDN fetches.

use reqwest::blocking::Client;
use reqwest::header::{HeaderMap, HeaderName, HeaderValue, RANGE};
use std::collections::BTreeMap;
use std::io::{Read, Write};
use std::sync::OnceLock;
use std::time::Duration;

const MAX_RANGE_BYTES: usize = 8 * 1024 * 1024;
const MAX_FULL_RESPONSE_BYTES: u64 = 16 * 1024 * 1024;
const MAX_REDIRECTS: usize = 10;

static CLIENT: OnceLock<Result<Client, String>> = OnceLock::new();

fn http_client() -> Result<&'static Client, String> {
    CLIENT
        .get_or_init(|| {
            Client::builder()
                .connect_timeout(Duration::from_millis(2500))
                .timeout(Duration::from_millis(3800))
                .pool_idle_timeout(Duration::from_secs(15))
                .tcp_nodelay(true)
                .redirect(reqwest::redirect::Policy::custom(|attempt| {
                    if attempt.url().scheme() != "https" {
                        attempt.error("audio CDN redirect must use HTTPS")
                    } else if attempt.previous().len() >= MAX_REDIRECTS {
                        attempt.error("too many audio CDN redirects")
                    } else {
                        attempt.follow()
                    }
                }))
                .build()
                .map_err(|e| e.to_string())
        })
        .as_ref()
        .map_err(Clone::clone)
}

fn build_request_headers(headers: &str, start: u64, end: u64) -> Result<HeaderMap, String> {
    let trimmed = headers.trim();
    let mut map = if trimmed == "{}" {
        HeaderMap::with_capacity(1)
    } else {
        let fields: BTreeMap<String, String> =
            serde_json::from_str(trimmed).map_err(|e| e.to_string())?;
        let mut parsed = HeaderMap::with_capacity(fields.len() + 1);
        for (name, value) in fields {
            parsed.insert(
                HeaderName::from_bytes(name.as_bytes()).map_err(|e| e.to_string())?,
                HeaderValue::from_str(&value).map_err(|e| e.to_string())?,
            );
        }
        parsed
    };

    let mut range_buf = [0u8; 64];
    let range_cap = range_buf.len();
    let range_len = {
        let mut cursor = &mut range_buf[..];
        write!(cursor, "bytes={start}-{end}").map_err(|e| e.to_string())?;
        range_cap - cursor.len()
    };
    map.insert(
        RANGE,
        HeaderValue::from_bytes(&range_buf[..range_len]).map_err(|e| e.to_string())?,
    );
    Ok(map)
}

pub(crate) fn response_bytes(
    status: u16,
    mut bytes: Vec<u8>,
    start: u64,
    end: u64,
) -> Result<Vec<u8>, String> {
    let count = end
        .checked_sub(start)
        .and_then(|n| n.checked_add(1))
        .and_then(|n| usize::try_from(n).ok())
        .ok_or("invalid audio range")?;
    match status {
        206 if bytes.len() == count => Ok(bytes),
        206 => Err(format!(
            "short CDN range: expected {count}, received {}",
            bytes.len()
        )),
        200 => {
            let from = usize::try_from(start).map_err(|_| "range overflow")?;
            let to = from.checked_add(count).ok_or("range overflow")?;
            if to > bytes.len() {
                return Err("truncated full CDN response".into());
            }
            if from > 0 {
                bytes.copy_within(from..to, 0);
            }
            bytes.truncate(count);
            Ok(bytes)
        }
        _ => Err(format!("CDN HTTP {status}")),
    }
}

pub(crate) fn fetch(url: &str, headers: &str, start: u64, end: u64) -> Result<Vec<u8>, String> {
    let count = end
        .checked_sub(start)
        .and_then(|n| n.checked_add(1))
        .and_then(|n| usize::try_from(n).ok())
        .ok_or("invalid audio range")?;
    if count > MAX_RANGE_BYTES {
        return Err("audio range too large".into());
    }

    let client = http_client()?;
    let parsed = reqwest::Url::parse(url).map_err(|e| e.to_string())?;
    if parsed.scheme() != "https" {
        return Err("audio CDN must use HTTPS".into());
    }

    let request_headers = build_request_headers(headers, start, end)?;
    let response = client
        .get(parsed)
        .headers(request_headers)
        .send()
        .map_err(|e| format!("CDN transport: {}", e.without_url()))?;

    let status = response.status().as_u16();
    let max_read = match status {
        206 => (count as u64).checked_add(1).ok_or("range overflow")?,
        200 => {
            let needed = end.checked_add(1).ok_or("range overflow")?;
            if needed > MAX_FULL_RESPONSE_BYTES {
                return Err("full CDN response exceeds limit".into());
            }
            needed
        }
        _ => return Err(format!("CDN HTTP {status}")),
    };

    // Reserve +1 on 206 so read_to_end's final EOF check does not reallocate and double the buffer.
    let cap = if status == 206 {
        count.saturating_add(1)
    } else {
        (max_read as usize).min(262_144)
    };
    let mut bytes = Vec::with_capacity(cap);
    response
        .take(max_read)
        .read_to_end(&mut bytes)
        .map_err(|e| e.to_string())?;
    response_bytes(status, bytes, start, end)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn connection_failure_does_not_disclose_a_signed_url() {
        let result = fetch(
            "https://127.0.0.1:0/audio?signature=test-private-cdn-signature",
            "{}",
            0,
            1,
        );
        let error = result.unwrap_err();
        assert!(
            !error.contains("test-private-cdn-signature"),
            "transport leaked a signed URL"
        );
    }

    #[test]
    fn partial_content_must_have_the_requested_length() {
        assert_eq!(response_bytes(206, vec![1, 2, 3], 10, 12).unwrap(), vec![1, 2, 3]);
        assert!(response_bytes(206, vec![1, 2], 10, 12).is_err());
    }

    #[test]
    fn full_response_is_sliced_by_absolute_range() {
        assert_eq!(response_bytes(200, vec![0, 1, 2, 3, 4], 2, 3).unwrap(), vec![2, 3]);
        assert!(response_bytes(200, vec![0, 1], 2, 3).is_err());
    }

    #[test]
    fn rejects_server_errors_and_invalid_ranges() {
        assert!(response_bytes(503, vec![], 0, 1).is_err());
        assert!(response_bytes(206, vec![], 9, 8).is_err());
    }
}
