import { createClient } from "npm:@supabase/supabase-js@2";
import { AccessToken, RoomServiceClient, TrackSource } from "npm:livekit-server-sdk@2.21.0";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Content-Type": "application/json",
};
const reply = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: cors });

const hex = (bytes: Uint8Array) =>
  Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");

async function sha256(value: string): Promise<string> {
  return hex(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value))));
}

function randomCode(length = 12): string {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const bytes = crypto.getRandomValues(new Uint8Array(length));
  return Array.from(bytes, (b) => alphabet[b % alphabet.length]).join("");
}

function cleanName(value: unknown): string {
  const name = String(value ?? "").replace(/[\u0000-\u001f\u007f]/g, "").trim().slice(0, 32);
  return name || "Guest";
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (req.method !== "POST") return reply({ error: "POST only" }, 405);

  try {
    const url = Deno.env.get("SUPABASE_URL");
    const raw = Deno.env.get("SUPABASE_SECRET_KEYS");
    const serviceKey = raw ? JSON.parse(raw).default : Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
    const livekitUrl = Deno.env.get("LIVEKIT_URL");
    const livekitKey = Deno.env.get("LIVEKIT_API_KEY");
    const livekitSecret = Deno.env.get("LIVEKIT_API_SECRET");
    if (!url || !serviceKey || !livekitUrl || !livekitKey || !livekitSecret) {
      return reply({ error: "Server configuration missing" }, 500);
    }

    const db = createClient(url, serviceKey, { auth: { persistSession: false, autoRefreshToken: false } });
    const body = await req.json();
    const action = String(body.action ?? "");

    // Host-only room controls. The LiveKit API secret never leaves this function.
    if (action === "list" || action === "mute" || action === "remove" || action === "close") {
      const hostKey = (req.headers.get("authorization") || "").replace(/^Bearer\s+/i, "").trim();
      if (!hostKey) return reply({ error: "Missing host authorization" }, 401);
      const hostHash = await sha256(hostKey);
      const roomName = String(body.room_name ?? "").trim();
      const identity = String(body.identity ?? "").trim();
      if (!roomName || (action !== "list" && !identity)) return reply({ error: "Missing room or participant" }, 400);

      const { data: hostRoom, error: hostRoomError } = await db
        .from("pbo_guest_rooms")
        .select("room_name,expires_at,revoked_at")
        .eq("room_name", roomName)
        .eq("host_token_hash", hostHash)
        .maybeSingle();
      if (hostRoomError || !hostRoom || hostRoom.revoked_at || Date.parse(hostRoom.expires_at) <= Date.now()) {
        return reply({ error: "Unauthorized host or expired room" }, 403);
      }

      const roomService = new RoomServiceClient(livekitUrl, livekitKey, livekitSecret);
      if (action === "close") {
        const { error: revokeError } = await db.from("pbo_guest_rooms")
          .update({ revoked_at: new Date().toISOString() })
          .eq("room_name", roomName)
          .eq("host_token_hash", hostHash);
        if (revokeError) throw revokeError;
        try { await roomService.deleteRoom(roomName); } catch { /* Room may already be empty or closed. */ }
        return reply({ ok: true, closed: true });
      }
      if (action === "list") {
        const participants = await roomService.listParticipants(roomName);
        const guests = participants.filter((participant) => !participant.identity.startsWith("host-"));
        return reply({
          ok: true,
          participants: guests.map((participant) => ({
            identity: participant.identity,
            name: participant.name,
            tracks: (participant.tracks ?? []).map((track) => ({
              sid: track.sid,
              source: String(track.source),
              type: String(track.type),
              muted: track.muted === true,
            })),
          })),
        });
      }
      if (action === "remove") {
        await roomService.removeParticipant(roomName, identity);
        return reply({ ok: true, removed: identity });
      }

      const trackSid = String(body.track_sid ?? "").trim();
      const muted = body.muted === true;
      if (!trackSid) return reply({ error: "Missing track SID" }, 400);
      const participant = await roomService.getParticipant(roomName, identity);
      const ownsTrack = participant.tracks?.some((track) => track.sid === trackSid);
      if (!ownsTrack) return reply({ error: "Track does not belong to this participant" }, 404);
      await roomService.mutePublishedTrack(roomName, identity, trackSid, muted);
      return reply({ ok: true, identity, track_sid: trackSid, muted });
    }

    if (action === "create") {
      const hostKey = (req.headers.get("authorization") || "").replace(/^Bearer\s+/i, "").trim();
      if (!hostKey) return reply({ error: "Missing host authorization" }, 401);
      const hostHash = await sha256(hostKey);
      const { data: adminRow, error: adminError } = await db
        .from("admin_sync_keys").select("id").eq("token_hash", hostHash).maybeSingle();
      if (adminError || !adminRow) return reply({ error: "Unauthorized host" }, 401);

      const code = randomCode();
      const roomName = "pbo-" + crypto.randomUUID();
      const expiresAt = new Date(Date.now() + 4 * 60 * 60 * 1000).toISOString();
      const { error: insertError } = await db.from("pbo_guest_rooms").insert({
        room_name: roomName,
        invite_hash: await sha256(code),
        host_token_hash: hostHash,
        expires_at: expiresAt,
      });
      if (insertError) throw insertError;

      const hostToken = new AccessToken(livekitKey, livekitSecret, {
        identity: "host-" + crypto.randomUUID(),
        name: "PBO Host",
        ttl: "4h",
      });
      hostToken.addGrant({
        roomJoin: true,
        room: roomName,
        roomAdmin: true,
        canPublish: false,
        canPublishData: false,
        canSubscribe: true,
      });
      return reply({
        ok: true,
        room_name: roomName,
        server_url: livekitUrl,
        host_token: await hostToken.toJwt(),
        guest_code: code,
        expires_at: expiresAt,
      });
    }

    if (action === "join") {
      const code = String(body.code ?? "").toUpperCase().replace(/[^A-Z2-9]/g, "").slice(0, 12);
      if (code.length !== 12) return reply({ error: "Invalid invitation code" }, 400);
      const { data: room, error: roomError } = await db
        .from("pbo_guest_rooms")
        .select("id,room_name,expires_at,revoked_at")
        .eq("invite_hash", await sha256(code))
        .maybeSingle();
      if (roomError || !room || room.revoked_at || Date.parse(room.expires_at) <= Date.now()) {
        return reply({ error: "Invitation is invalid, expired, or closed" }, 403);
      }

      // A valid invite is not enough: only admit the guest while the PBO host
      // is actually connected to this room. This prevents joining an ended session.
      const roomService = new RoomServiceClient(livekitUrl, livekitKey, livekitSecret);
      const activeParticipants = await roomService.listParticipants(room.room_name);
      const hostIsConnected = activeParticipants.some((participant) => participant.identity.startsWith("host-"));
      if (!hostIsConnected) {
        return reply({ error: "The host is not live right now. Ask the host to start a new invitation." }, 410);
      }

      const identity = "guest-" + crypto.randomUUID();
      const guestToken = new AccessToken(livekitKey, livekitSecret, {
        identity,
        name: cleanName(body.name),
        ttl: "4h",
      });
      guestToken.addGrant({
        roomJoin: true,
        room: room.room_name,
        canPublish: true,
        canPublishData: false,
        canSubscribe: true,
        canPublishSources: [TrackSource.CAMERA, TrackSource.MICROPHONE],
      });
      return reply({
        ok: true,
        server_url: livekitUrl,
        room_name: room.room_name,
        token: await guestToken.toJwt(),
        identity,
        expires_at: room.expires_at,
      });
    }

    return reply({ error: "Unknown action" }, 400);
  } catch (error) {
    return reply({ error: error instanceof Error ? error.message : "Guest token request failed" }, 500);
  }
});
