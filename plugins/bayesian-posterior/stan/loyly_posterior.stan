// Hierarchical Bayesian Dawid-Skene + IRT 3PL C4 plate model for Löyly cycles.
// Grounded in Carpenter et al. (arXiv:2405.19521) and UK AISI HiBayES:
//   - C4 plates (non-centered): mu -> alpha[c] -> beta[k] -> nu[i], plus cycle draw delta[t]
//   - Marginalized latent spec-gap indicator g[i] ~ Bernoulli(pi)
//   - Reporter reliability (s, f) with s > f via softplus(eta) + optional judge golden anchors
//   - Layered deduplicated Allure tool reporters (1 observation per item/tool/cycle)
//   - Deterministic item anchors z_det in {0, 1}
//   - Isolated instrument truth omega ~ Beta(50 + oracle_pass, 1 + oracle_fail)
//   - In-model Posterior Predictive Checks (PPC) and cycle transition probabilities

data {
  int<lower=1> C;
  int<lower=1> K;
  int<lower=1> I;
  int<lower=1> T;
  int<lower=1> G;
  int<lower=0> J;

  array[K] int<lower=1, upper=C> c_of_k;
  array[I] int<lower=1, upper=K> k_of_i;

  int<lower=1> N_obs;
  array[N_obs] int<lower=1, upper=I> i_of_v;
  array[N_obs] int<lower=1, upper=T> t_of_v;
  array[N_obs] int<lower=1, upper=G> g_of_v;
  array[N_obs] int<lower=0, upper=1> v;
  array[N_obs] int<lower=0, upper=1> obs_anchored;
  array[N_obs] real<lower=0, upper=1> obs_anchor_z;

  int<lower=0> N_tool;
  array[N_tool] int<lower=1, upper=I> i_of_r;
  array[N_tool] int<lower=1, upper=T> t_of_r;
  array[N_tool] int<lower=1, upper=J> j_of_r;
  array[N_tool] int<lower=0, upper=1> r;
  array[N_tool] int<lower=0, upper=1> tool_anchored;
  array[N_tool] real<lower=0, upper=1> tool_anchor_z;

  array[G] int<lower=0, upper=1> grader_anchored;
  vector<lower=0>[G] grader_a;
  vector<lower=0>[G] grader_b;
  vector<lower=0>[G] grader_c;
  vector<lower=0>[G] grader_d;

  real<lower=0, upper=1> rho;
  int<lower=0> oracle_pass;
  int<lower=0> oracle_total;
}

parameters {
  real mu;
  real<lower=0> sC;
  real<lower=0> sK;
  real<lower=0> sI;
  real<lower=0> sT;
  real<lower=0, upper=1> pi;

  vector[C] alpha_raw;
  vector[K] beta_raw;
  vector[I] nu_raw;
  vector[T] delta_raw;

  vector<lower=0, upper=1>[G] f_g;
  vector[G] eta_g;
  vector<lower=0, upper=1>[G] s_anchor;

  vector<lower=0, upper=1>[J] f_j;
  vector[J] eta_j;

  real<lower=0, upper=1> omega;
}

transformed parameters {
  vector[C] alpha = mu + sC * alpha_raw;
  vector[K] beta;
  vector[I] nu = sI * nu_raw;
  vector[T] delta = sT * delta_raw;

  for (k in 1:K) {
    beta[k] = alpha[c_of_k[k]] + sK * beta_raw[k];
  }

  vector<lower=0, upper=1>[G] s_g;
  for (g in 1:G) {
    if (grader_anchored[g] == 1) {
      s_g[g] = s_anchor[g];
    } else {
      real fc = fmin(1.0 - 1e-6, fmax(1e-6, f_g[g]));
      s_g[g] = inv_logit(logit(fc) + log1p_exp(eta_g[g]));
    }
  }

  vector<lower=0, upper=1>[J] s_j;
  for (j in 1:J) {
    real fc = fmin(1.0 - 1e-6, fmax(1e-6, f_j[j]));
    s_j[j] = inv_logit(logit(fc) + log1p_exp(eta_j[j]));
  }

  vector[I] ll0 = rep_vector(0.0, I);
  vector[I] ll1 = rep_vector(0.0, I);

  for (n in 1:N_obs) {
    int i = i_of_v[n];
    int t = t_of_v[n];
    int g = g_of_v[n];
    if (obs_anchored[n] == 1) {
      real p_det = fmin(1.0 - 1e-9, fmax(1e-9, obs_anchor_z[n] * s_g[g] + (1.0 - obs_anchor_z[n]) * f_g[g]));
      real ll = bernoulli_lpmf(v[n] | p_det);
      ll0[i] += ll;
      ll1[i] += ll;
    } else {
      real th = inv_logit(beta[k_of_i[i]] + nu[i] + delta[t]);
      real p0 = fmin(1.0 - 1e-9, fmax(1e-9, th * s_g[g] + (1.0 - th) * f_g[g]));
      real p1 = fmin(1.0 - 1e-9, fmax(1e-9, rho * s_g[g] + (1.0 - rho) * f_g[g]));
      ll0[i] += bernoulli_lpmf(v[n] | p0);
      ll1[i] += bernoulli_lpmf(v[n] | p1);
    }
  }

  for (m in 1:N_tool) {
    int i = i_of_r[m];
    int t = t_of_r[m];
    int j = j_of_r[m];
    if (tool_anchored[m] == 1) {
      real p_det = fmin(1.0 - 1e-9, fmax(1e-9, tool_anchor_z[m] * s_j[j] + (1.0 - tool_anchor_z[m]) * f_j[j]));
      real ll = bernoulli_lpmf(r[m] | p_det);
      ll0[i] += ll;
      ll1[i] += ll;
    } else {
      real th = inv_logit(beta[k_of_i[i]] + nu[i] + delta[t]);
      real p0 = fmin(1.0 - 1e-9, fmax(1e-9, th * s_j[j] + (1.0 - th) * f_j[j]));
      real p1 = fmin(1.0 - 1e-9, fmax(1e-9, rho * s_j[j] + (1.0 - rho) * f_j[j]));
      ll0[i] += bernoulli_lpmf(r[m] | p0);
      ll1[i] += bernoulli_lpmf(r[m] | p1);
    }
  }

  vector[I] p_gap;
  real log_pi = log(pi);
  real log_1m_pi = log1m(pi);
  for (i in 1:I) {
    real a = log_pi + ll1[i];
    real b = log_1m_pi + ll0[i];
    p_gap[i] = exp(a - log_sum_exp(a, b));
  }
}

model {
  mu ~ normal(0.0, 1.5);
  sC ~ normal(0.0, 1.0);
  sK ~ normal(0.0, 1.0);
  sI ~ normal(0.0, 1.0);
  sT ~ normal(0.0, 1.0);
  pi ~ beta(1.0, 4.0);

  alpha_raw ~ std_normal();
  beta_raw ~ std_normal();
  nu_raw ~ std_normal();
  delta_raw ~ std_normal();

  for (g in 1:G) {
    if (grader_anchored[g] == 1) {
      s_anchor[g] ~ beta(grader_a[g], grader_b[g]);
      f_g[g] ~ beta(grader_c[g], grader_d[g]);
      eta_g[g] ~ std_normal();
    } else {
      f_g[g] ~ beta(1.0, 9.0);
      eta_g[g] ~ normal(4.4, 1.0);
      s_anchor[g] ~ beta(9.0, 1.0);
    }
  }

  for (j in 1:J) {
    f_j[j] ~ beta(1.0, 9.0);
    eta_j[j] ~ normal(4.4, 1.0);
  }

  omega ~ beta(50.0 + oracle_pass, 1.0 + fmax(0.0, oracle_total - oracle_pass));

  for (i in 1:I) {
    target += log_sum_exp(log_1m_pi + ll0[i], log_pi + ll1[i]);
  }
}

generated quantities {
  real spec_completeness = inv_logit(mu);
  vector[K] comp_carry = inv_logit(beta);
  vector[I] theta_last;
  real ppc_pass_rate = 0.0;
  vector[T] ppc_cycle_rate = rep_vector(0.0, T);
  array[T] int cyc_counts = rep_array(0, T);

  for (i in 1:I) {
    theta_last[i] = inv_logit(beta[k_of_i[i]] + nu[i] + delta[T]);
  }

  for (n in 1:N_obs) {
    int i = i_of_v[n];
    int t = t_of_v[n];
    int g = g_of_v[n];
    real pz;
    if (obs_anchored[n] == 1) {
      pz = obs_anchor_z[n];
    } else {
      real th = inv_logit(beta[k_of_i[i]] + nu[i] + delta[t]);
      pz = (1.0 - p_gap[i]) * th + p_gap[i] * rho;
    }
    real p_obs = fmin(1.0 - 1e-9, fmax(1e-9, pz * s_g[g] + (1.0 - pz) * f_g[g]));
    int hit = bernoulli_rng(p_obs);
    ppc_pass_rate += hit;
    ppc_cycle_rate[t] += hit;
    cyc_counts[t] += 1;
  }

  ppc_pass_rate /= N_obs;
  for (t in 1:T) {
    if (cyc_counts[t] > 0) {
      ppc_cycle_rate[t] /= cyc_counts[t];
    }
  }

  real p_improved = 0.0;
  real p_regressed = 0.0;
  if (T >= 2) {
    for (i in 1:I) {
      real b = beta[k_of_i[i]];
      real th1 = inv_logit(b + nu[i] + delta[T - 1]);
      real th2 = inv_logit(b + nu[i] + delta[T]);
      if (th2 > th1) p_improved += 1.0;
      if (th2 < th1) p_regressed += 1.0;
    }
    p_improved /= I;
    p_regressed /= I;
  }
}
