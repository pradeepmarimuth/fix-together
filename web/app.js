"use strict";

const main = document.querySelector("#main");
const account = document.querySelector("#account");
const demoPassword = "FixTogether123!";
const demos = [
  ["Asha", "asha@fix.test"], ["Dev", "dev@fix.test"], ["Ira", "ira@fix.test"],
  ["Coordinator", "coordinator@fix.test"], ["Technician", "tech@fix.test"]
];
const categories = ["Plumbing", "Electrical", "Appliance", "General"];
const money = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR" });
const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });
let session;

try {
  session = JSON.parse(sessionStorage.getItem("fix-session"));
} catch {
  sessionStorage.removeItem("fix-session");
}

function escapeHtml(value) {
  const special = { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" };
  return String(value ?? "").replace(/[&<>"']/g, character => special[character]);
}

async function api(path, body) {
  const headers = new Headers();
  if (session) headers.set("Authorization", "Bearer " + session.token);
  if (body !== undefined) headers.set("Content-Type", "application/json");
  let response;
  try {
    response = await fetch("/api/" + path, {
      method: body === undefined ? "GET" : "POST",
      headers,
      body: body === undefined ? undefined : JSON.stringify(body)
    });
  } catch {
    throw new Error("Could not connect. Check that FixTogether is running.");
  }
  const data = await response.json().catch(() => null);
  if (response.status === 401 && session) {
    signOut("Your session ended. Sign in again.");
    throw new Error("Session ended.");
  }
  if (!response.ok) {
    throw new Error(data?.message || (response.status === 403
      ? "Your account cannot perform this action." : "The request could not be completed."));
  }
  return data;
}

function showMessage(target, message, kind = "error") {
  target.className = "notice " + kind;
  target.textContent = message;
}

function formAction(form, action) {
  form.addEventListener("submit", async event => {
    event.preventDefault();
    const button = form.querySelector('button[type="submit"]');
    const notice = form.querySelector("[role='status']");
    showMessage(notice, "");
    button.disabled = true;
    try {
      await action(new FormData(form));
    } catch (error) {
      showMessage(notice, error.message);
    } finally {
      button.disabled = false;
    }
  });
}

function signOut(message = "") {
  session = null;
  sessionStorage.removeItem("fix-session");
  renderLogin(message);
}

function renderLogin(message = "") {
  account.replaceChildren();
  main.innerHTML = `
    <div class="grid login">
      <section class="intro">
        <div>
          <p class="eyebrow">Apartment repairs</p>
          <h1>Share the visit.<br>Split the fee.</h1>
          <p class="lead">Group similar repair requests from your building into one technician visit. Each apartment gets its own time slot.</p>
        </div>
        <p>Residents, coordinators, and technicians use the same dashboard.</p>
      </section>
      <section class="card stack">
        <h2>Sign in</h2>
        <form id="login-form">
          <label>Email <input name="email" type="email" autocomplete="username" required></label>
          <label>Password <input name="password" type="password" autocomplete="current-password" required></label>
          <button type="submit" class="button">Sign in</button>
          <p role="status" class="notice"></p>
        </form>
        <div class="demo stack">
          <p class="meta">Choose a demo account to fill in its sign-in details.</p>
          <div class="demo-options">${demos.map(([name, email]) =>
            `<button type="button" class="button secondary small" data-email="${email}">${name}</button>`).join("")}</div>
        </div>
      </section>
    </div>`;
  const form = document.querySelector("#login-form");
  showMessage(form.querySelector("[role='status']"), message);
  main.querySelectorAll("[data-email]").forEach(button => {
    button.addEventListener("click", () => {
      form.elements.email.value = button.dataset.email;
      form.elements.password.value = demoPassword;
      form.querySelector('[type="submit"]').focus();
    });
  });
  formAction(form, async data => {
    session = await api("auth/login", Object.fromEntries(data));
    sessionStorage.setItem("fix-session", JSON.stringify(session));
    await renderDashboard();
  });
}

function renderHeader(profile) {
  account.innerHTML = `<div class="account">
    <span class="profile-name">${escapeHtml(profile.name)}</span>
    <button type="button" class="button secondary small">Sign out</button>
  </div>`;
  account.querySelector("button").addEventListener("click", () => signOut());
}

function dashboardTitle(label, title, detail) {
  return `<div class="hero"><p class="eyebrow">${escapeHtml(label)}</p>
    <h1>${escapeHtml(title)}</h1><p class="lead">${escapeHtml(detail)}</p></div>`;
}

function appointmentDetails(appointment, includeResident) {
  return `
    <div class="row"><h3>${includeResident
      ? escapeHtml(appointment.residentName) + " · Apt " + escapeHtml(appointment.unitNumber)
      : escapeHtml(appointment.category)}</h3>
      <span class="pill">${money.format(appointment.feeSharePaise / 100)} share</span></div>
    <p class="meta">${dateTime.format(new Date(appointment.startsAt))} – ${new Intl.DateTimeFormat(undefined,
      { timeStyle: "short" }).format(new Date(appointment.endsAt))}</p>
    <p>${escapeHtml(appointment.description)}</p>`;
}

function visitList(appointments, heading) {
  const visits = new Map();
  appointments.forEach(appointment => {
    if (!visits.has(appointment.visitId)) visits.set(appointment.visitId, []);
    visits.get(appointment.visitId).push(appointment);
  });
  return `<section class="visits"><h2>${heading}</h2>${visits.size
    ? [...visits.values()].map(slots => {
      const first = slots[0];
      return `<div class="visit stack">
        <div><h3>${escapeHtml(first.category)} · ${escapeHtml(first.building)}</h3>
        <p class="meta">${escapeHtml(first.technicianName)} · ${money.format(first.calloutFeePaise / 100)} total call-out fee</p>
        <p class="meta">${first.confirmed ? "Confirmed" : `${slots.filter(slot => slot.accepted).length} of ${slots.length} slots accepted`}</p></div>
        <ul class="list">${slots.map(slot => `<li>${appointmentDetails(slot, true)}</li>`).join("")}</ul>
      </div>`;
    }).join("")
    : '<p class="empty">No visits yet.</p>'}</section>`;
}

function renderResident(profile, repairs, appointments, message) {
  const booked = new Map(appointments.map(appointment => [appointment.repairId, appointment]));
  main.innerHTML = dashboardTitle(profile.building, "Your repairs",
    "Request a repair, then review your time slot and fee share when a coordinator proposes a visit.") + `
    <div class="grid">
      <div class="card stack">
        <h2>Request a repair</h2>
        <form id="repair-form">
          <div class="two-fields">
            <label>Apartment <input name="unitNumber" maxlength="20" placeholder="e.g. 203" required></label>
            <label>Category <select name="category" required>
              ${categories.map(category => `<option>${category}</option>`).join("")}
            </select></label>
          </div>
          <label>What needs fixing? <textarea name="description" maxlength="500" required></textarea></label>
          <button class="button" type="submit">Send request</button>
          <p class="notice" role="status"></p>
        </form>
      </div>
      <div class="card stack">
        <h2>Your requests</h2>
        ${repairs.length ? `<ul class="list">${repairs.map(repair => {
          const appointment = booked.get(repair.id);
          return `<li>
            <div class="row"><h3>${escapeHtml(repair.category)} · Apt ${escapeHtml(repair.unitNumber)}</h3>
              <span class="pill ${appointment?.confirmed ? "" : "waiting"}">${appointment?.confirmed
                ? "Confirmed" : appointment?.accepted ? "Accepted" : appointment ? "Proposed" : "Waiting"}</span></div>
            <p>${escapeHtml(repair.description)}</p>
            ${appointment ? `<p class="meta">${dateTime.format(new Date(appointment.startsAt))}
              · ${escapeHtml(appointment.technicianName)} · ${money.format(appointment.feeSharePaise / 100)} share</p>
              ${!appointment.accepted ? `<form data-accept="${repair.id}">
                <button type="submit" class="button secondary small">Accept slot and fee</button>
                <p class="notice" role="status"></p>
              </form>` : ""}` : ""}
          </li>`;
        }).join("")}</ul>` : '<p class="empty">You haven’t requested a repair yet.</p>'}
      </div>
    </div>`;
  const form = main.querySelector("#repair-form");
  showMessage(form.querySelector("[role='status']"), message, "success");
  main.querySelectorAll("[data-accept]").forEach(acceptForm => {
    formAction(acceptForm, async () => {
      await api(`bookings/${acceptForm.dataset.accept}/accept`, {});
      await renderDashboard("Slot accepted.");
    });
  });
  formAction(form, async data => {
    await api("repairs", Object.fromEntries(data));
    await renderDashboard("Repair request sent.");
  });
}

function groupPending(repairs, bookedIds) {
  const groups = new Map();
  repairs.filter(repair => !bookedIds.has(repair.id)).forEach(repair => {
    const key = JSON.stringify([repair.building, repair.category]);
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(repair);
  });
  return [...groups.values()];
}

function renderCoordinator(repairs, appointments, technicians, message) {
  const groups = groupPending(repairs, new Set(appointments.map(appointment => appointment.repairId)));
  main.innerHTML = dashboardTitle("Coordinator", "Plan a shared visit",
    "Group at least two pending requests from the same building and category. Each request gets its own slot.") + `
    <p id="booking-message" class="notice success" role="status">${escapeHtml(message)}</p>
    <div class="card stack">
      ${groups.length ? `
        <label>Building and repair category
          <select id="group-picker">
            ${groups.map(([first, ...others], index) => `<option value="${index}">${escapeHtml(first.building)} ·
              ${escapeHtml(first.category)} (${others.length + 1})</option>`).join("")}
          </select>
        </label>
        <div id="group-details"></div>` : '<p class="empty">There are no pending repair requests.</p>'}
    </div>
    ${visitList(appointments, "Shared visits")}`;
  if (!groups.length) return;
  const picker = document.querySelector("#group-picker");
  const renderSelected = () => renderGroup(groups[Number(picker.value)], technicians);
  picker.addEventListener("change", renderSelected);
  renderSelected();
}

function renderGroup(group, technicians) {
  const details = document.querySelector("#group-details");
  if (group.length < 2) {
    const repair = group[0];
    details.innerHTML = `<p>${escapeHtml(repair.residentName)} · Apt ${escapeHtml(repair.unitNumber)} ·
      ${escapeHtml(repair.description)}</p><p class="meta">Waiting for another matching request.</p>`;
    return;
  }
  details.innerHTML = `<form id="booking-form">
    <ul class="list">${[...group].reverse().map((repair, index) => `
      <li><label class="checkbox-line">
        <input type="checkbox" name="repairIds" value="${repair.id}" ${index < 12 ? "checked" : ""}>
        <span><strong>${escapeHtml(repair.residentName)} · Apt ${escapeHtml(repair.unitNumber)}</strong>
          <span class="meta">${escapeHtml(repair.description)}</span></span>
      </label></li>`).join("")}</ul>
    <div class="two-fields">
      <label>Technician <select name="technicianEmail" required>
        <option value="">Choose a technician</option>
        ${technicians.map(person => `<option value="${escapeHtml(person.email)}">${escapeHtml(person.name)}</option>`).join("")}
      </select></label>
      <label>Visit start <input name="startsAt" type="datetime-local" required></label>
      <label>Minutes per apartment <input name="minutesPerApartment" type="number" min="15" max="120" value="30" required></label>
      <label>Total call-out fee (₹) <input name="fee" type="number" min="0" max="100000" step="0.01" value="600" required></label>
    </div>
    <p class="hint" id="fee-preview" aria-live="polite"></p>
    <button type="submit" class="button">Propose shared visit</button>
    <p role="status" class="notice"></p>
  </form>`;
  const form = details.querySelector("form");
  const preview = details.querySelector("#fee-preview");
  function updatePreview() {
    const data = new FormData(form);
    const count = data.getAll("repairIds").length;
    const paise = Math.round(Number(data.get("fee")) * 100);
    if (count < 2 || count > 12) {
      preview.textContent = "Choose 2 to 12 requests.";
      return;
    }
    const base = Math.floor(paise / count);
    const extra = paise % count;
    const share = money.format(base / 100);
    const split = extra ? `${share}–${money.format((base + 1) / 100)}` : share;
    preview.textContent = `${count} slots · ${split} per request`;
  }
  form.addEventListener("input", updatePreview);
  updatePreview();
  formAction(form, async data => {
    await api("bookings", {
      repairIds: data.getAll("repairIds").map(Number),
      technicianEmail: data.get("technicianEmail"),
      startsAt: new Date(data.get("startsAt")).toISOString(),
      minutesPerApartment: Number(data.get("minutesPerApartment")),
      calloutFeePaise: Math.round(Number(data.get("fee")) * 100)
    });
    await renderDashboard("Visit proposed. Each resident can now accept their slot.");
  });
}

async function renderDashboard(message = "") {
  const current = session;
  if (!current) return;
  const profile = current.profile;
  renderHeader(profile);
  main.innerHTML = '<p role="status">Loading your dashboard…</p>';
  try {
    const appointments = api("bookings");
    if (profile.role === "RESIDENT") {
      const [repairs, slots] = await Promise.all([api("repairs"), appointments]);
      if (session === current) renderResident(profile, repairs, slots, message);
    } else if (profile.role === "COORDINATOR") {
      const [repairs, slots, technicians] = await Promise.all([api("repairs"), appointments, api("auth/technicians")]);
      if (session === current) renderCoordinator(repairs, slots, technicians, message);
    } else {
      const slots = await appointments;
      if (session === current) {
        main.innerHTML = dashboardTitle("Technician", "Your visits", "Check your assigned buildings, repair details, and apartment time slots.")
          + visitList(slots, "Assigned visits");
      }
    }
  } catch (error) {
    if (session !== current) return;
    main.innerHTML = '<div class="card stack"><p class="error" role="status"></p><button type="button" class="button secondary">Try again</button></div>';
    main.querySelector("p").textContent = error.message;
    main.querySelector("button").addEventListener("click", () => renderDashboard());
  }
}

if (session?.token && session?.profile) renderDashboard();
else renderLogin();
